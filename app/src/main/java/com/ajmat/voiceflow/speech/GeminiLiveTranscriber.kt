package com.ajmat.voiceflow.speech

import android.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Direct phone-to-Gemini streaming client. The long-lived API key is never
 * stored on the device; Vercel returns a one-use ephemeral Live API token.
 */
class GeminiLiveTranscriber(
    private val language: String,
    private val onPartialTranscript: (String) -> Unit = {}
) {
    companion object {
        const val MODEL = "models/gemini-3.5-transcribe-live"
        private const val WS_PATH =
            "ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContentConstrained"
        private const val PCM_MIME = "audio/pcm;rate=16000"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val tokenHttp = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
        private val liveHttp = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private val setupLatch = CountDownLatch(1)
    @Volatile private var finalLatch = CountDownLatch(1)
    private val failure = AtomicReference<String?>(null)
    private val connectionStage = AtomicReference("not_started")
    private val transcriptLock = Any()
    private var finalTranscript = ""
    private var interimTranscript = ""
    @Volatile private var socket: WebSocket? = null
    @Volatile private var connected = false
    @Volatile private var closed = false

    val isConnected: Boolean
        get() = connected && !closed && socket != null

    /**
     * Starts a fresh dictation turn on the existing Live socket.
     * Gemini's audioStreamEnd flushes the previous turn; the socket remains reusable.
     */
    @Synchronized
    fun beginNewTurn() {
        if (!isConnected) throw IOException("Gemini Live connection is not ready; reconnect and try again.")
        failure.get()?.let { throw IOException(it) }
        synchronized(transcriptLock) {
            finalTranscript = ""
            interimTranscript = ""
            finalLatch = CountDownLatch(1)
        }
        connectionStage.set("ready_for_new_turn")
    }

    @Throws(IOException::class)
    fun connect() {
        connectionStage.set("requesting_ephemeral_token")
        val token = requestEphemeralToken()
        connectionStage.set("opening_websocket")
        // Match Google's SDK: constrained Live endpoint + access_token query value.
        // The slash in auth_tokens/<id> is intentionally preserved.
        val url = ("https://generativelanguage.googleapis.com/" + WS_PATH)
            .toHttpUrl()
            .newBuilder()
            .encodedQuery("access_token=$token")
            .build()

        val request = Request.Builder().url(url).build()
        socket = liveHttp.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                connectionStage.set("websocket_open")
                val languageCodes = org.json.JSONArray().apply {
                    GeminiLanguagePolicy.codesFor(language).forEach { put(it) }
                }
                val transcriptionConfig = JSONObject()
                if (languageCodes.length() > 0) {
                    transcriptionConfig.put("languageCodes", languageCodes)
                }
                val setup = JSONObject().put(
                    "setup",
                    JSONObject()
                        .put("model", MODEL)
                        .put(
                            "generationConfig",
                            JSONObject().put("responseModalities", org.json.JSONArray().put("TEXT"))
                        )
                        .put("inputAudioTranscription", transcriptionConfig)
                )
                if (!webSocket.send(setup.toString())) {
                    connectionStage.set("setup_send_failed")
                    failure.compareAndSet(null, "Could not send Gemini Live setup.")
                    setupLatch.countDown()
                } else {
                    connectionStage.set("waiting_for_setup_complete")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerMessage(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                // Gemini's WebSocket transport may deliver JSON as a binary frame.
                handleServerMessage(bytes.utf8())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                connectionStage.set("websocket_failure")
                val httpDetail = response?.let {
                    " HTTP " + it.code + (if (it.message.isNotBlank()) " " + it.message else "") +
                        (try { it.peekBody(512).string().takeIf { body -> body.isNotBlank() }?.let { body -> " · " + body } ?: "" } catch (_: Exception) { "" })
                }.orEmpty()
                failure.compareAndSet(null, (t.message ?: "Gemini Live WebSocket failed.") + httpDetail)
                setupLatch.countDown()
                finalLatch.countDown()
                connected = false
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (!connected) {
                    connectionStage.set("websocket_closing_before_setup")
                    failure.compareAndSet(null, GeminiLiveConnectionErrors.closedBeforeSetup(code, reason))
                    setupLatch.countDown()
                }
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                val wasConnected = connected
                connected = false
                if (!wasConnected) {
                    connectionStage.set("websocket_closed_before_setup")
                    failure.compareAndSet(null, GeminiLiveConnectionErrors.closedBeforeSetup(code, reason))
                    // A close before setupComplete is a completed failure, not a setup timeout.
                    setupLatch.countDown()
                }
                if (!closed && code != 1000) {
                    failure.compareAndSet(null, "Gemini Live closed (code " + code + "). " + reason)
                    finalLatch.countDown()
                }
            }
        })

        if (!setupLatch.await(20, TimeUnit.SECONDS)) {
            val lastStage = connectionStage.get()
            cancel()
            throw IOException(GeminiLiveConnectionErrors.setupTimeout(lastStage))
        }
        failure.get()?.let { throw IOException(it) }
        if (!connected) throw IOException("Gemini Live did not complete session setup.")
    }

    private fun handleServerMessage(text: String) {
        try {
            val root = JSONObject(text)
            if (root.has("setupComplete") || root.has("setup_complete")) {
                connectionStage.set("setup_complete")
                connected = true
                setupLatch.countDown()
                return
            }
            val serverContent = root.optJSONObject("serverContent")
                ?: root.optJSONObject("server_content")
            if (serverContent != null) {
                val interim = serverContent.optJSONObject("interimInputTranscription")
                    ?: serverContent.optJSONObject("interim_input_transcription")
                val interimText = interim?.optString("text").orEmpty()
                if (interimText.isNotBlank()) {
                    synchronized(transcriptLock) { interimTranscript = interimText }
                    onPartialTranscript(interimText)
                }

                val final = serverContent.optJSONObject("inputTranscription")
                    ?: serverContent.optJSONObject("input_transcription")
                val finalText = final?.optString("text").orEmpty().trim()
                if (finalText.isNotBlank()) {
                    synchronized(transcriptLock) {
                        finalTranscript = mergeTranscript(finalTranscript, finalText)
                        interimTranscript = ""
                    }
                    finalLatch.countDown()
                }
            }
            val serverError = root.optJSONObject("error")
            if (serverError != null) {
                connectionStage.set("server_error")
                failure.compareAndSet(
                    null,
                    serverError.optString("message", "Gemini Live returned an error.")
                )
                setupLatch.countDown()
                finalLatch.countDown()
            }
        } catch (_: Exception) {
            connectionStage.set("invalid_server_message")
            failure.compareAndSet(null, "Could not read Gemini Live response.")
            setupLatch.countDown()
            finalLatch.countDown()
        }
    }

    @Throws(IOException::class)
    fun sendPcmChunk(pcm16: ByteArray) {
        if (pcm16.isEmpty()) return
        failure.get()?.let { throw IOException(it) }
        val activeSocket = socket ?: throw IOException("Gemini Live session is not connected.")
        if (!connected || closed) throw IOException("Gemini Live session is not ready.")
        if (activeSocket.queueSize() > 1_000_000L) {
            throw IOException("Network is too slow; Gemini audio send queue is full.")
        }
        val audio = JSONObject()
            .put("mimeType", PCM_MIME)
            .put("data", Base64.encodeToString(pcm16, Base64.NO_WRAP))
        val message = JSONObject().put("realtimeInput", JSONObject().put("audio", audio))
        if (!activeSocket.send(message.toString())) {
            throw IOException("Gemini Live rejected an audio chunk.")
        }
    }

    @Throws(IOException::class)
    fun finish(keepSessionOpen: Boolean = false): String {
        val activeSocket = socket ?: throw IOException("Gemini Live session is not connected.")
        failure.get()?.let { throw IOException(it) }
        val endMessage = JSONObject().put(
            "realtimeInput",
            JSONObject().put("audioStreamEnd", true)
        )
        if (!activeSocket.send(endMessage.toString())) {
            throw IOException("Could not finish the Gemini audio stream.")
        }

        val turnLatch = finalLatch
        turnLatch.await(6, TimeUnit.SECONDS)
        failure.get()?.let { throw IOException(it) }
        val result = synchronized(transcriptLock) {
            if (finalTranscript.isNotBlank()) finalTranscript.trim() else interimTranscript.trim()
        }
        if (keepSessionOpen) {
            connectionStage.set("ready_for_next_turn")
        } else {
            close()
        }
        if (result.isBlank()) {
            throw IOException("Gemini did not return any speech text. Check the microphone and try again.")
        }
        return result
    }

    fun cancel() {
        closed = true
        connected = false
        try { socket?.cancel() } catch (_: Exception) { }
        socket = null
    }

    private fun close() {
        closed = true
        connected = false
        try { socket?.close(1000, "dictation finished") } catch (_: Exception) { }
        socket = null
    }

    @Throws(IOException::class)
    private fun requestEphemeralToken(): String {
        var lastError: IOException? = null
        for (endpoint in VoiceFlowEndpoints.tokenEndpoints) {
            val body = JSONObject().put("language", normalizeLanguage(language)).toString()
                .toRequestBody(JSON_MEDIA_TYPE)
            val request = Request.Builder()
                .url(endpoint)
                .post(body)
                .header("Accept", "application/json")
                .build()
            try {
                tokenHttp.newCall(request).execute().use { response ->
                    val responseText = response.body?.string().orEmpty()
                    val json = try { JSONObject(responseText) } catch (_: Exception) { JSONObject() }
                    if (!response.isSuccessful) {
                        val error = json.optJSONObject("error")
                        throw IOException(
                            error?.optString("message")
                                ?: "Token server returned HTTP " + response.code
                        )
                    }
                    val token = json.optString("token")
                    if (!token.startsWith("auth_tokens/")) {
                        throw IOException("Token server returned an invalid Gemini session token.")
                    }
                    return token
                }
            } catch (error: IOException) {
                val host = endpoint.substringAfter("https://").substringBefore("/")
                lastError = IOException("Token request via $host failed: " + (error.message ?: "network error"), error)
            }
        }
        throw lastError ?: IOException("Could not reach the VoiceFlow token gateway.")
    }

    private fun normalizeLanguage(value: String): String =
        when (value.trim().lowercase()) {
            "hi", "hindi", "hinglish" -> "hi"
            "en", "english" -> "en"
            else -> "auto"
        }

    private fun mergeTranscript(existing: String, next: String): String {
        if (existing.isBlank()) return next
        if (next.startsWith(existing)) return next
        if (existing.startsWith(next)) return existing
        return (existing.trimEnd() + " " + next.trimStart()).trim()
    }
}

object GeminiWavTranscriber {
    @Throws(IOException::class)
    fun transcribe(
        file: File,
        language: String,
        onPartialTranscript: (String) -> Unit = {}
    ): String {
        val session = GeminiLiveTranscriber(language, onPartialTranscript)
        try {
            session.connect()
            FileInputStream(file).use { input ->
                var remainingHeader = 44L
                while (remainingHeader > 0L) {
                    val skipped = input.skip(remainingHeader)
                    if (skipped <= 0L) break
                    remainingHeader -= skipped
                }
                val buffer = ByteArray(3_200)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count > 0) {
                        session.sendPcmChunk(if (count == buffer.size) buffer else buffer.copyOf(count))
                    }
                }
            }
            return session.finish()
        } catch (error: Exception) {
            session.cancel()
            throw error
        }
    }
}
