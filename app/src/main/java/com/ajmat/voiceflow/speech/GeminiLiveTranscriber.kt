package com.ajmat.voiceflow.speech

import android.os.SystemClock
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
    private val onPartialTranscript: (String) -> Unit = {},
    private val onGoAway: () -> Unit = {}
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
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
    }

    @Volatile private var setupLatch = CountDownLatch(1)
    private val failure = AtomicReference<String?>(null)
    private val connectionStage = AtomicReference("not_started")
    private val transcriptLock = java.lang.Object()
    private var finalTranscript = ""
    private var interimTranscript = ""
    private var finalTranscriptFinished = false
    private var turnCompleteReceived = false
    private var lastFinalTranscriptAtMs = 0L
    private var lastAudioEndAtMs = 0L
    @Volatile private var socket: WebSocket? = null
    @Volatile private var connected = false
    @Volatile private var closed = false
    @Volatile private var authToken: String? = null
    @Volatile private var sessionResumptionHandle: String? = null
    @Volatile private var socketGeneration = 0
    @Volatile private var goAwayNotified = false

    val isConnected: Boolean
        get() = connected && !closed && socket != null

    val canResume: Boolean
        get() = !sessionResumptionHandle.isNullOrBlank() && !closed

    /** Starts a fresh dictation turn on the existing Live socket. */
    @Synchronized
    fun beginNewTurn() {
        if (!isConnected) throw IOException("Gemini Live connection is not ready; reconnect and try again.")
        failure.get()?.let { throw IOException(it) }
        synchronized(transcriptLock) {
            finalTranscript = ""
            interimTranscript = ""
            finalTranscriptFinished = false
            turnCompleteReceived = false
            lastFinalTranscriptAtMs = 0L
        }
        connectionStage.set("ready_for_new_turn")
    }

    @Throws(IOException::class)
    fun connect() {
        connectionStage.set("requesting_ephemeral_token")
        failure.set(null)
        val token = requestEphemeralToken()
        authToken = token
        connectionStage.set("opening_websocket")
        openSocket(token, handle = null)
    }

    /**
     * Proactively resumes the same Gemini conversation after GoAway.
     * The ephemeral token authorizes resumption; no new token is consumed.
     */
    @Synchronized
    @Throws(IOException::class)
    fun resumeSession() {
        if (closed) throw IOException("Gemini Live session was closed.")
        val token = authToken ?: throw IOException("Gemini Live resume token is unavailable.")
        val handle = sessionResumptionHandle
            ?: throw IOException("Gemini has not provided a resumable session handle.")
        failure.set(null)
        connected = false
        goAwayNotified = false
        connectionStage.set("resuming_session")
        openSocket(token, handle)
    }

    @Throws(IOException::class)
    private fun openSocket(token: String, handle: String?) {
        val generation: Int
        val previousSocket: WebSocket?
        synchronized(this) {
            socketGeneration += 1
            generation = socketGeneration
            previousSocket = socket
            connected = false
            setupLatch = CountDownLatch(1)
        }

        val latch = setupLatch
        val url = ("https://generativelanguage.googleapis.com/" + WS_PATH)
            .toHttpUrl()
            .newBuilder()
            .encodedQuery("access_token=$token")
            .build()
        val request = Request.Builder().url(url).build()
        val newSocket = liveHttp.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (generation != socketGeneration) return
                connectionStage.set(if (handle.isNullOrBlank()) "websocket_open" else "resume_websocket_open")
                val languageCodes = org.json.JSONArray().apply {
                    GeminiLanguagePolicy.codesFor(language).forEach { put(it) }
                }
                val transcriptionConfig = JSONObject()
                if (languageCodes.length() > 0) {
                    transcriptionConfig.put("languageCodes", languageCodes)
                }
                val resumptionConfig = JSONObject()
                if (!handle.isNullOrBlank()) resumptionConfig.put("handle", handle)
                val setupBody = JSONObject()
                    .put("model", MODEL)
                    .put(
                        "generationConfig",
                        JSONObject().put("responseModalities", org.json.JSONArray().put("TEXT"))
                    )
                    .put("inputAudioTranscription", transcriptionConfig)
                    .put("sessionResumption", resumptionConfig)
                val setup = JSONObject().put("setup", setupBody)
                if (!webSocket.send(setup.toString())) {
                    connectionStage.set("setup_send_failed")
                    failure.compareAndSet(null, "Could not send Gemini Live setup.")
                    latch.countDown()
                } else {
                    connectionStage.set("waiting_for_setup_complete")
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (generation == socketGeneration) handleServerMessage(text, generation)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (generation == socketGeneration) handleServerMessage(bytes.utf8(), generation)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (generation != socketGeneration) return
                connectionStage.set("websocket_failure")
                val httpDetail = response?.let {
                    " HTTP " + it.code + (if (it.message.isNotBlank()) " " + it.message else "") +
                        (try { it.peekBody(512).string().takeIf { body -> body.isNotBlank() }?.let { body -> " · " + body } ?: "" } catch (_: Exception) { "" })
                }.orEmpty()
                failure.compareAndSet(null, (t.message ?: "Gemini Live WebSocket failed.") + httpDetail)
                latch.countDown()
                synchronized(transcriptLock) { transcriptLock.notifyAll() }
                connected = false
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (generation != socketGeneration) return
                if (!connected) {
                    connectionStage.set("websocket_closing_before_setup")
                    failure.compareAndSet(null, GeminiLiveConnectionErrors.closedBeforeSetup(code, reason))
                    latch.countDown()
                }
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (generation != socketGeneration) return
                val wasConnected = connected
                connected = false
                if (!wasConnected) {
                    connectionStage.set("websocket_closed_before_setup")
                    failure.compareAndSet(null, GeminiLiveConnectionErrors.closedBeforeSetup(code, reason))
                    latch.countDown()
                }
                if (!closed) {
                    failure.compareAndSet(null, "Gemini Live closed unexpectedly (code " + code + "). " + reason)
                    synchronized(transcriptLock) { transcriptLock.notifyAll() }
                }
            }
        })
        socket = newSocket
        try { previousSocket?.cancel() } catch (_: Exception) { }

        if (!latch.await(20, TimeUnit.SECONDS)) {
            val lastStage = connectionStage.get()
            if (generation == socketGeneration) cancel()
            throw IOException(GeminiLiveConnectionErrors.setupTimeout(lastStage))
        }
        failure.get()?.let { throw IOException(it) }
        if (!connected) throw IOException("Gemini Live did not complete session setup.")
        connectionStage.set(if (handle.isNullOrBlank()) "setup_complete" else "session_resumed")
    }

    private fun handleServerMessage(text: String, generation: Int) {
        try {
            val root = JSONObject(text)
            if (root.has("setupComplete") || root.has("setup_complete")) {
                if (generation != socketGeneration) return
                connectionStage.set("setup_complete")
                connected = true
                setupLatch.countDown()
                return
            }

            val resumptionUpdate = root.optJSONObject("sessionResumptionUpdate")
                ?: root.optJSONObject("session_resumption_update")
            if (resumptionUpdate != null) {
                val resumable = resumptionUpdate.optBoolean("resumable", false)
                val newHandle = resumptionUpdate.optString("newHandle").orEmpty()
                    .ifBlank { resumptionUpdate.optString("new_handle").orEmpty() }
                if (resumable && newHandle.isNotBlank()) {
                    sessionResumptionHandle = newHandle
                    connectionStage.set("resumption_handle_updated")
                }
            }

            val goAway = root.optJSONObject("goAway") ?: root.optJSONObject("go_away")
            if (goAway != null && !goAwayNotified) {
                goAwayNotified = true
                connectionStage.set("go_away_received")
                onGoAway()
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
                        finalTranscript = GeminiTranscriptCompletionPolicy.merge(finalTranscript, finalText)
                        interimTranscript = ""
                        finalTranscriptFinished = finalTranscriptFinished ||
                            (final?.optBoolean("finished", false) == true)
                        lastFinalTranscriptAtMs = SystemClock.elapsedRealtime()
                        transcriptLock.notifyAll()
                    }
                }
                val turnComplete = serverContent.optBoolean("turnComplete") ||
                    serverContent.optBoolean("turn_complete")
                if (turnComplete) {
                    synchronized(transcriptLock) {
                        turnCompleteReceived = true
                        transcriptLock.notifyAll()
                    }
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
                synchronized(transcriptLock) { transcriptLock.notifyAll() }
            }
        } catch (_: Exception) {
            connectionStage.set("invalid_server_message")
            failure.compareAndSet(null, "Could not read Gemini Live response.")
            setupLatch.countDown()
            synchronized(transcriptLock) { transcriptLock.notifyAll() }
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

    /** Ends an empty/silent turn without waiting for an impossible transcript. */
    @Synchronized
    /**
     * Replays a local WAV backup without flooding OkHttp's send queue.
     * Healthy uplinks drain immediately; slow uplinks apply backpressure.
     */
    @Throws(IOException::class)
    fun sendBufferedPcmChunk(pcm16: ByteArray) {
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        while (true) {
            failure.get()?.let { throw IOException(it) }
            val activeSocket = socket ?: throw IOException("Gemini Live session is not connected.")
            if (!connected || closed) throw IOException("Gemini Live session is not ready.")
            if (activeSocket.queueSize() <= 512_000L) break
            if (SystemClock.elapsedRealtime() >= deadline) {
                throw IOException("Network could not drain the buffered audio queue.")
            }
            try {
                Thread.sleep(20L)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Buffered audio replay was interrupted.", interrupted)
            }
        }
        sendPcmChunk(pcm16)
    }

    @Throws(IOException::class)
    fun finishEmptyTurn() {
        val activeSocket = socket ?: throw IOException("Gemini Live session is not connected.")
        if (!isConnected) throw IOException("Gemini Live session is not ready.")
        synchronized(transcriptLock) {
            finalTranscript = ""
            interimTranscript = ""
            finalTranscriptFinished = false
            turnCompleteReceived = false
            lastFinalTranscriptAtMs = 0L
            lastAudioEndAtMs = SystemClock.elapsedRealtime()
        }
        val endMessage = JSONObject().put(
            "realtimeInput",
            JSONObject().put("audioStreamEnd", true)
        )
        if (!activeSocket.send(endMessage.toString())) {
            throw IOException("Could not finish the empty Gemini audio stream.")
        }
        synchronized(transcriptLock) {
            val deadline = SystemClock.elapsedRealtime() + 450L
            while (!turnCompleteReceived && failure.get() == null) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0L) break
                transcriptLock.wait(minOf(remaining, 150L))
            }
        }
        failure.get()?.let { throw IOException(it) }
        connectionStage.set("ready_for_next_turn")
    }

    @Throws(IOException::class)
    fun finish(keepSessionOpen: Boolean = false): String {
        val activeSocket = socket ?: throw IOException("Gemini Live session is not connected.")
        failure.get()?.let { throw IOException(it) }
        // Completion markers sent while audio is still streaming are stale. Keep
        // the latest text but require a fresh post-end quiet window before insert.
        val audioEndAtMs = SystemClock.elapsedRealtime()
        synchronized(transcriptLock) {
            finalTranscriptFinished = false
            turnCompleteReceived = false
            lastAudioEndAtMs = audioEndAtMs
            lastFinalTranscriptAtMs = audioEndAtMs
        }
        val endMessage = JSONObject().put(
            "realtimeInput",
            JSONObject().put("audioStreamEnd", true)
        )
        if (!activeSocket.send(endMessage.toString())) {
            throw IOException("Could not finish the Gemini audio stream.")
        }

        val result = awaitFinalTranscript()
        failure.get()?.let { throw IOException(it) }
        if (keepSessionOpen) {
            connectionStage.set("ready_for_next_turn")
        } else {
            close()
        }
        return result
    }

    @Throws(IOException::class)
    private fun awaitFinalTranscript(): String {
        val timeoutMs = 25_000L
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        synchronized(transcriptLock) {
            while (true) {
                failure.get()?.let { throw IOException(it) }
                val now = SystemClock.elapsedRealtime()
                val quietFor = if (lastFinalTranscriptAtMs == 0L) 0L
                    else now - lastFinalTranscriptAtMs
                val finalText = finalTranscript.trim()
                if (GeminiTranscriptCompletionPolicy.isReady(
                        finalText = finalText,
                        finalFinished = finalTranscriptFinished,
                        turnComplete = turnCompleteReceived,
                        quietForMs = quietFor,
                        timeSinceAudioEndMs = now - lastAudioEndAtMs
                    )
                ) {
                    return finalText
                }

                val remaining = deadline - now
                if (remaining <= 0L) {
                    throw IOException(
                        if (finalText.isNotBlank()) {
                            "Gemini transcription did not confirm completion. Please try again; no partial text was inserted."
                        } else {
                            "Gemini did not return a completed transcript. Please try again."
                        }
                    )
                }
                val requiredQuiet = GeminiTranscriptCompletionPolicy.requiredQuietMs(
                    finalFinished = finalTranscriptFinished,
                    turnComplete = turnCompleteReceived
                )
                val quietRemaining = if (lastFinalTranscriptAtMs == 0L) 1_000L
                    else (requiredQuiet - quietFor).coerceAtLeast(1L)
                val postEndRemaining =
                    (GeminiTranscriptCompletionPolicy.MIN_POST_AUDIO_END_MS -
                        (now - lastAudioEndAtMs)).coerceAtLeast(1L)
                transcriptLock.wait(minOf(remaining, quietRemaining, postEndRemaining))
            }
        }
    }

    fun cancel() {
        closed = true
        connected = false
        socketGeneration += 1
        try { socket?.cancel() } catch (_: Exception) { }
        socket = null
        authToken = null
        sessionResumptionHandle = null
    }

    private fun close() {
        closed = true
        connected = false
        socketGeneration += 1
        try { socket?.close(1000, "dictation finished") } catch (_: Exception) { }
        socket = null
        authToken = null
        sessionResumptionHandle = null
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
                        session.sendBufferedPcmChunk(if (count == buffer.size) buffer else buffer.copyOf(count))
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
