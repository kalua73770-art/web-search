package com.ajmat.voiceflow.overlay

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import com.ajmat.voiceflow.MainActivity
import com.ajmat.voiceflow.accessibility.VoiceFlowAccessibilityService
import com.ajmat.voiceflow.audio.AudioRecorder
import com.ajmat.voiceflow.logging.VoiceFlowLog
import com.ajmat.voiceflow.speech.GeminiConnectionIdlePolicy
import com.ajmat.voiceflow.speech.GeminiConnectionRecoveryPolicy
import com.ajmat.voiceflow.speech.GeminiLiveTranscriber
import com.ajmat.voiceflow.speech.GeminiTranscriptFormatter
import com.ajmat.voiceflow.speech.GeminiWavTranscriber
import java.io.File
import java.util.concurrent.Executors

class VoiceFlowOverlayService : Service() {
    companion object {
        const val ACTION_STOP = "com.ajmat.voiceflow.action.STOP_OVERLAY"
        const val ACTION_RECONNECT = "com.ajmat.voiceflow.action.RECONNECT"
        @Volatile private var activeInstance: VoiceFlowOverlayService? = null
        private const val CHANNEL_ID = "voiceflow_overlay"
        private const val NOTIFICATION_ID = 7101

        fun onKeyboardVisibilityChanged(visible: Boolean) {
            val service = activeInstance ?: return
            service.mainHandler.post {
                val enabled = service.getSharedPreferences("voiceflow", Context.MODE_PRIVATE)
                    .getBoolean("overlay_enabled", false)
                val shouldShow = VoiceFlowOverlayVisibilityPolicy.shouldShow(
                    voiceFlowEnabled = enabled,
                    keyboardVisible = visible
                )
                if (shouldShow) {
                    service.showOverlay()
                } else {
                    service.hideOverlay()
                }
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var windowManager: WindowManager? = null
    private var overlayButton: Button? = null
    private var windowLayout: WindowManager.LayoutParams? = null

    @Volatile private var recorder: AudioRecorder? = null
    @Volatile private var transcriber: GeminiLiveTranscriber? = null
    @Volatile private var recording = false
    @Volatile private var processing = false
    @Volatile private var connectionConnecting = false
    @Volatile private var connectionGeneration = 0
    @Volatile private var pendingStartRequested = false
    @Volatile private var serviceStopping = false
    @Volatile private var rotateAfterCurrentTurn = false
    @Volatile private var lastUserActivityAtMs = 0L
    @Volatile private var reconnectAttempt = 0

    private val reconnectRunnable: Runnable = Runnable {
        if (serviceStopping || recording || processing || connectionConnecting) return@Runnable
        if (shouldMaintainLiveConnection()) {
            VoiceFlowLog.info(this, "Retrying the Gemini Live connection after a socket disconnect.")
            warmConnection()
        }
    }

    private val idleCloseRunnable: Runnable = Runnable { handleIdleClose() }

    private fun handleIdleClose() {
        if (serviceStopping || !keepConnectionWarm()) return
        if (recording || processing) {
            mainHandler.postDelayed(idleCloseRunnable, 1_000L)
            return
        }
        val idleForMs = if (lastUserActivityAtMs == 0L) GeminiConnectionIdlePolicy.IDLE_TIMEOUT_MS
            else (SystemClock.elapsedRealtime() - lastUserActivityAtMs).coerceAtLeast(0L)
        if (GeminiConnectionIdlePolicy.shouldClose(idleForMs)) {
            VoiceFlowLog.info(this, "Closing Gemini Live after ten minutes without dictation.")
            closeLiveSession()
            renderState("READY")
        } else {
            scheduleIdleClose()
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        createNotificationChannel()
        VoiceFlowLog.info(this, "Gemini Live floating service created.")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val preferences = getSharedPreferences("voiceflow", Context.MODE_PRIVATE)
        if (intent?.action == ACTION_STOP) {
            preferences.edit().putBoolean("overlay_enabled", false).apply()
            stopEverything(startId)
            return START_NOT_STICKY
        }

        val enabled = preferences.getBoolean("overlay_enabled", false)
        if (!VoiceFlowServiceStartPolicy.shouldStart(intent?.action, ACTION_STOP, enabled)) {
            VoiceFlowLog.info(this, "Ignoring service start because VoiceFlow is disabled.")
            finishAndStop(startId)
            return START_NOT_STICKY
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
        } catch (error: Exception) {
            VoiceFlowLog.error(this, "Could not start microphone foreground service.", error)
            finishAndStop(startId)
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            VoiceFlowLog.warn(this, "Overlay permission is missing; VoiceFlow service will stop.")
            finishAndStop(startId)
            return START_NOT_STICKY
        }

        serviceStopping = false
        // Keep the service and Gemini connection alive, but attach the floating
        // mic only after Accessibility confirms that the software keyboard is visible.
        VoiceFlowLog.info(this, "VoiceFlow is ON; waiting for keyboard visibility before showing the floating mic.")
        VoiceFlowAccessibilityService.instance?.refreshKeyboardState()

        if (intent?.action == ACTION_RECONNECT) {
            if (!recording && !processing) {
                closeLiveSession()
                if (keepConnectionWarm()) warmConnection()
            } else {
                VoiceFlowLog.info(this, "Settings changed during an active dictation; new settings apply after it finishes.")
            }
        } else if (keepConnectionWarm()) {
            warmConnection()
        }
        return START_STICKY
    }

    private fun showOverlay() {
        if (overlayButton != null) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        val mic = Button(this).apply {
            text = "🎙"
            textSize = 18f
            isAllCaps = false
            minWidth = 0
            minHeight = 0
            setPadding(0, 0, 0, 0)
            gravity = Gravity.CENTER
            includeFontPadding = false
            stateListAnimator = null
            contentDescription = "Start VoiceFlow dictation"
            background = circleBackground(0xFF263FBD.toInt())
            setTextColor(0xFFFFFFFF.toInt())
            setOnClickListener {
                if (recording) stopAndTranscribe() else startRecording()
            }
        }

        val layout = WindowManager.LayoutParams(
            dp(46),
            dp(46),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(14)
            y = dp(190)
        }

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        mic.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = layout.x
                    startY = layout.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > dp(5)) moved = true
                    if (moved) {
                        layout.x = (startX - dx).coerceAtLeast(0)
                        layout.y = (startY + dy).coerceAtLeast(0)
                        try { windowManager?.updateViewLayout(mic, layout) } catch (_: Exception) { }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) view.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }

        try {
            windowManager?.addView(mic, layout)
            overlayButton = mic
            windowLayout = layout
            renderState("READY")
            VoiceFlowLog.info(this, "Single 46dp draggable VoiceFlow mic attached.")
        } catch (error: Exception) {
            overlayButton = null
            windowLayout = null
            VoiceFlowLog.error(this, "Unable to attach floating mic.", error)
            finishAndStop()
        }
    }

    private fun hideOverlay() {
        try { overlayButton?.let { windowManager?.removeView(it) } } catch (_: Exception) { }
        overlayButton = null
        windowLayout = null
    }

    private fun startRecording() {
        if (recording || processing) return
        lastUserActivityAtMs = SystemClock.elapsedRealtime()
        cancelReconnect()
        if (connectionConnecting) {
            pendingStartRequested = true
            renderState("CONNECT")
            return
        }

        cancelIdleClose()
        val readySession = transcriber
        if (readySession?.isConnected == true) {
            beginRecordingWithSession(readySession)
            return
        }

        pendingStartRequested = true
        warmConnection()
    }

    /**
     * Establishes one Live connection when VoiceFlow is enabled. The same
     * WebSocket is reused for successive tap-to-talk turns until Google closes it.
     */
    private fun createLiveTranscriber(language: String): GeminiLiveTranscriber {
        lateinit var session: GeminiLiveTranscriber
        session = GeminiLiveTranscriber(
            language = language,
            onPartialTranscript = {
                mainHandler.post {
                    if (recording) renderState("HEARING")
                }
            },
            onGoAway = {
                mainHandler.post { handleGoAway(session) }
            },
            onDisconnected = { reason ->
                mainHandler.post { handleUnexpectedDisconnect(session, reason) }
            }
        )
        return session
    }

    private fun warmConnection() {
        if (serviceStopping) return
        if (lastUserActivityAtMs == 0L) lastUserActivityAtMs = SystemClock.elapsedRealtime()
        cancelReconnect()
        if (connectionConnecting) return
        val existing = transcriber
        if (existing?.isConnected == true) {
            scheduleIdleClose()
            if (pendingStartRequested) {
                pendingStartRequested = false
                beginRecordingWithSession(existing)
            } else {
                renderState("READY")
            }
            return
        }

        connectionConnecting = true
        val attempt = ++connectionGeneration
        val language = getSharedPreferences("voiceflow", Context.MODE_PRIVATE)
            .getString("language", "auto") ?: "auto"
        VoiceFlowLog.info(this, "Opening persistent Gemini Live connection; language=" + language + ".")

        worker.execute {
            var newSession: GeminiLiveTranscriber? = null
            try {
                val connectedSession = createLiveTranscriber(language)
                newSession = connectedSession
                val connectStartedAtMs = SystemClock.elapsedRealtime()
                connectedSession.connect()
                VoiceFlowLog.info(this, "Gemini Live connection setup completed in " +
                    (SystemClock.elapsedRealtime() - connectStartedAtMs) + "ms.")
                if (serviceStopping || attempt != connectionGeneration) {
                    connectedSession.cancel()
                    return@execute
                }
                val previousSession = transcriber
                transcriber = connectedSession
                if (previousSession !== connectedSession) previousSession?.cancel()
                mainHandler.post {
                    if (attempt != connectionGeneration) return@post
                    connectionConnecting = false
                    if (serviceStopping) return@post
                    if (!connectedSession.isConnected) {
                        handleUnexpectedDisconnect(connectedSession, "Socket closed immediately after setup.")
                        return@post
                    }
                    reconnectAttempt = 0
                    rotateAfterCurrentTurn = false
                    VoiceFlowLog.info(this, "Gemini Live warm connection ready for tap-to-talk.")
                    scheduleIdleClose()
                    if (pendingStartRequested) {
                        pendingStartRequested = false
                        beginRecordingWithSession(connectedSession)
                    } else {
                        renderState("READY")
                    }
                }
            } catch (error: Exception) {
                newSession?.cancel()
                mainHandler.post {
                    if (attempt != connectionGeneration) return@post
                    connectionConnecting = false
                    if (!serviceStopping && shouldMaintainLiveConnection()) {
                        renderState(if (pendingStartRequested) "CONNECT" else "READY")
                        VoiceFlowLog.error(this, "Could not prepare the Gemini Live connection; automatic retry scheduled.", error)
                        scheduleReconnect()
                    } else if (!serviceStopping) {
                        pendingStartRequested = false
                        renderState("ERROR")
                        VoiceFlowLog.error(this, "Could not prepare the Gemini Live connection.", error)
                    }
                }
            }
        }
    }

    private fun beginRecordingWithSession(session: GeminiLiveTranscriber) {
        if (serviceStopping || recording || processing) return
        cancelIdleClose()
        lastUserActivityAtMs = SystemClock.elapsedRealtime()
        lastUserActivityAtMs = SystemClock.elapsedRealtime()
        if (!session.isConnected) {
            transcriber = null
            pendingStartRequested = true
            warmConnection()
            return
        }

        processing = true
        renderState("CONNECT")
        worker.execute {
            var failedRecorder: AudioRecorder? = null
            try {
                session.beginNewTurn()
                val newRecorder = AudioRecorder(this)
                failedRecorder = newRecorder
                newRecorder.start { pcm -> session.sendPcmChunk(pcm) }
                recorder = newRecorder

                mainHandler.post {
                    if (serviceStopping) {
                        newRecorder.cancel()
                        return@post
                    }
                    processing = false
                    recording = true
                    renderState("HEARING")
                    VoiceFlowLog.info(this, "Gemini Live microphone is streaming; tap the mic again to finish.")
                }
            } catch (error: Exception) {
                failedRecorder?.cancel()
                session.cancel()
                if (transcriber === session) transcriber = null
                recorder = null
                mainHandler.post {
                    processing = false
                    recording = false
                    if (!serviceStopping) {
                        renderState("ERROR")
                        VoiceFlowLog.error(this, "Could not start microphone capture.", error)
                    }
                }
            }
        }
    }

    private fun stopAndTranscribe() {
        if (!recording || processing) return
        recording = false
        processing = true
        renderState("FINAL")

        val activeRecorder = recorder
        val activeSession = transcriber
        lastUserActivityAtMs = SystemClock.elapsedRealtime()
        val keepOpen = keepConnectionWarm()
        val outputMode = getSharedPreferences("voiceflow", Context.MODE_PRIVATE)
            .getString("language", "auto") ?: "auto"
        VoiceFlowLog.info(this, "User ended dictation; waiting for final Gemini transcript.")

        worker.execute {
            var audioFile: File? = null
            var replayedFromLocalAudio = false
            try {
                // stop() joins the capture thread. Every PCM chunk has therefore
                // been queued before audioStreamEnd is sent on the same WebSocket.
                audioFile = activeRecorder?.stop()
                recorder = null

                if (activeRecorder?.hasSpeechLikeAudio != true) {
                    try {
                        activeSession?.finishEmptyTurn()
                    } catch (emptyTurnError: Exception) {
                        activeSession?.cancel()
                        if (transcriber === activeSession) transcriber = null
                        VoiceFlowLog.warn(this, "Empty audio turn could not be closed cleanly; connection will reconnect on demand.")
                    }
                    audioFile?.delete()
                    audioFile = null
                    val shouldRotateAfterEmpty = rotateAfterCurrentTurn && keepOpen
                    mainHandler.post {
                        processing = false
                        if (serviceStopping) return@post
                        VoiceFlowLog.info(this, "No speech-like microphone audio detected; skipped Gemini transcription.")
                        renderState("READY")
                        when {
                            shouldRotateAfterEmpty && activeSession != null && transcriber === activeSession ->
                                rotateLiveSession(activeSession)
                            keepOpen && transcriber?.isConnected != true -> warmConnection()
                            keepOpen -> scheduleIdleClose()
                        }
                    }
                    return@execute
                }

                val sourceFile = audioFile
                    ?: throw IllegalStateException("Local audio backup is unavailable.")
                val liveStreamFailed = activeRecorder?.liveStreamFailed == true
                val rawText = if (liveStreamFailed || activeSession?.isConnected != true) {
                    activeSession?.cancel()
                    if (transcriber === activeSession) transcriber = null
                    replayedFromLocalAudio = true
                    VoiceFlowLog.warn(this, "Live audio stream was interrupted; retrying from the local WAV backup.")
                    GeminiWavTranscriber.transcribe(sourceFile, outputMode)
                } else {
                    val liveSession = activeSession
                        ?: throw IllegalStateException("Gemini Live session is unavailable.")
                    try {
                        liveSession.finish(keepSessionOpen = keepOpen)
                    } catch (liveError: Exception) {
                        liveSession.cancel()
                        if (transcriber === liveSession) transcriber = null
                        replayedFromLocalAudio = true
                        VoiceFlowLog.warn(this, "Live transcript did not complete; retrying the saved audio in a fresh session.")
                        GeminiWavTranscriber.transcribe(sourceFile, outputMode)
                    }
                }

                if (rawText.isBlank()) {
                    sourceFile.delete()
                    audioFile = null
                    if (transcriber === activeSession && activeSession?.isConnected != true) {
                        transcriber = null
                    }
                    mainHandler.post {
                        processing = false
                        if (serviceStopping) return@post
                        renderState("READY")
                        if (keepOpen && transcriber?.isConnected != true) warmConnection()
                        else if (keepOpen) scheduleIdleClose()
                    }
                    return@execute
                }

                val finalText = GeminiTranscriptFormatter.format(rawText, outputMode)
                sourceFile.delete()
                audioFile = null
                if (!keepOpen || replayedFromLocalAudio) {
                    if (transcriber === activeSession) transcriber = null
                }
                val shouldRotate = rotateAfterCurrentTurn && keepOpen && !replayedFromLocalAudio
                mainHandler.post {
                    processing = false
                    if (serviceStopping) return@post
                    val helper = VoiceFlowAccessibilityService.instance
                    val insertedDirectly = helper?.insertTextIntoFocusedField(finalText) == true
                    if (!ClipboardFallbackPolicy.shouldUseClipboard(insertedDirectly)) {
                        renderState("DONE")
                        VoiceFlowLog.info(this, "Transcript inserted directly; clipboard was left untouched.")
                    } else {
                        val pasted = fallbackClipboardPaste(finalText, helper)
                        if (pasted) {
                            renderState("DONE")
                        } else {
                            renderState("DONE")
                        }
                    }
                    mainHandler.postDelayed({
                        if (!recording && !processing && !connectionConnecting && overlayButton != null) {
                            renderState("READY")
                        }
                    }, 900)

                    when {
                        shouldRotate && activeSession != null -> rotateLiveSession(activeSession)
                        keepOpen && replayedFromLocalAudio -> warmConnection()
                        keepOpen -> scheduleIdleClose()
                    }
                }
            } catch (error: Exception) {
                audioFile?.delete()
                activeSession?.cancel()
                recorder = null
                if (transcriber === activeSession) transcriber = null
                mainHandler.post {
                    processing = false
                    if (!serviceStopping) {
                        renderState("ERROR")
                        VoiceFlowLog.error(this, "Gemini Live final transcription failed.", error)
                        if (keepOpen) {
                            mainHandler.postDelayed({
                                if (!serviceStopping && !recording && !processing && transcriber?.isConnected != true) {
                                    warmConnection()
                                }
                            }, 350)
                        }
                    }
                }
            }
        }
    }

    private fun fallbackClipboardPaste(
        text: String,
        helper: VoiceFlowAccessibilityService?
    ): Boolean {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Ajmat VoiceFlow", text))
        VoiceFlowLog.info(this, "Clipboard fallback used; dictated content withheld from diagnostics.")
        return helper?.pasteIntoFocusedField() == true
    }

    private fun renderState(state: String) {
        val button = overlayButton ?: return
        val connected = transcriber?.isConnected == true
        val (symbol, description) = when (state) {
            "CONNECT" -> "…" to "Connecting to Gemini Live"
            "HEARING" -> "■" to "Listening. Tap to finish dictation."
            "FINAL" -> "…" to "Preparing transcript"
            "DONE" -> "✓" to "Transcript inserted"
            "ERROR" -> "!" to "Connection or transcription error. Tap to retry."
            else -> "🎙" to if (connected) "Gemini Live connected. Start VoiceFlow dictation"
                else "Gemini Live disconnected. Tap to reconnect and dictate"
        }
        button.text = symbol
        button.contentDescription = description
        button.background = circleBackground(VoiceFlowIndicatorPolicy.colorFor(state, connected))
        button.isEnabled = state != "FINAL"
    }

    private fun circleBackground(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setStroke(dp(1), 0x55FFFFFF)
    }

    private fun cancelIdleClose() {
        mainHandler.removeCallbacks(idleCloseRunnable)
    }

    private fun scheduleIdleClose() {
        cancelIdleClose()
        if (keepConnectionWarm() && transcriber?.isConnected == true) {
            if (lastUserActivityAtMs == 0L) lastUserActivityAtMs = SystemClock.elapsedRealtime()
            val idleForMs = (SystemClock.elapsedRealtime() - lastUserActivityAtMs).coerceAtLeast(0L)
            val remainingMs = (GeminiConnectionIdlePolicy.IDLE_TIMEOUT_MS - idleForMs).coerceAtLeast(1L)
            mainHandler.postDelayed(idleCloseRunnable, remainingMs)
        }
    }

    private fun handleUnexpectedDisconnect(session: GeminiLiveTranscriber, reason: String) {
        if (serviceStopping || connectionConnecting || transcriber !== session) return
        VoiceFlowLog.warn(this, "Gemini Live socket disconnected: " + reason)
        if (recording || processing) {
            rotateAfterCurrentTurn = true
            return
        }

        transcriber = null
        session.cancel()
        if (shouldMaintainLiveConnection()) {
            scheduleReconnect(0L)
        } else {
            cancelReconnect()
            renderState("READY")
        }
    }

    private fun handleGoAway(session: GeminiLiveTranscriber) {
        if (serviceStopping || connectionConnecting || transcriber !== session) return
        VoiceFlowLog.info(this, "Gemini Live sent GoAway; preparing a fresh Live connection.")
        if (recording || processing) {
            rotateAfterCurrentTurn = true
        } else {
            rotateLiveSession(session)
        }
    }

    /**
     * A dictation session has no conversational context to preserve between
     * turns. Rotate with a fresh one-use token instead of reusing that token
     * with sessionResumption, which is unreliable for ephemeral credentials.
     */
    private fun rotateLiveSession(previousSession: GeminiLiveTranscriber) {
        if (serviceStopping || transcriber !== previousSession || connectionConnecting) return
        if (recording || processing) {
            rotateAfterCurrentTurn = true
            return
        }
        cancelIdleClose()
        cancelReconnect()
        connectionConnecting = true
        val attempt = ++connectionGeneration
        val language = getSharedPreferences("voiceflow", Context.MODE_PRIVATE)
            .getString("language", "auto") ?: "auto"
        VoiceFlowLog.info(this, "Opening a fresh Gemini Live session before the current socket expires.")

        worker.execute {
            var replacement: GeminiLiveTranscriber? = null
            try {
                val connectedReplacement = createLiveTranscriber(language)
                replacement = connectedReplacement
                val connectStartedAtMs = SystemClock.elapsedRealtime()
                connectedReplacement.connect()
                VoiceFlowLog.info(this, "Gemini Live rotation setup completed in " +
                    (SystemClock.elapsedRealtime() - connectStartedAtMs) + "ms.")
                if (serviceStopping || attempt != connectionGeneration) {
                    connectedReplacement.cancel()
                    return@execute
                }
                transcriber = connectedReplacement
                previousSession.cancel()
                mainHandler.post {
                    if (attempt != connectionGeneration) return@post
                    connectionConnecting = false
                    if (serviceStopping) return@post
                    if (!connectedReplacement.isConnected) {
                        handleUnexpectedDisconnect(connectedReplacement, "Socket closed immediately after rotation.")
                        return@post
                    }
                    rotateAfterCurrentTurn = false
                    reconnectAttempt = 0
                    VoiceFlowLog.info(this, "Gemini Live connection rotated successfully.")
                    if (pendingStartRequested) {
                        pendingStartRequested = false
                        beginRecordingWithSession(connectedReplacement)
                    } else {
                        renderState("READY")
                        scheduleIdleClose()
                    }
                }
            } catch (error: Exception) {
                replacement?.cancel()
                mainHandler.post {
                    if (attempt != connectionGeneration) return@post
                    connectionConnecting = false
                    if (transcriber === previousSession) transcriber = null
                    previousSession.cancel()
                    rotateAfterCurrentTurn = false
                    if (!serviceStopping) {
                        VoiceFlowLog.error(this, "Gemini Live rotation failed; automatic reconnect scheduled.", error)
                        scheduleReconnect()
                    }
                }
            }
        }
    }

    private fun shouldMaintainLiveConnection(): Boolean {
        if (lastUserActivityAtMs == 0L) lastUserActivityAtMs = SystemClock.elapsedRealtime()
        val idleForMs = (SystemClock.elapsedRealtime() - lastUserActivityAtMs).coerceAtLeast(0L)
        return GeminiConnectionRecoveryPolicy.shouldReconnect(keepConnectionWarm(), idleForMs)
    }

    private fun cancelReconnect() {
        mainHandler.removeCallbacks(reconnectRunnable)
    }

    private fun scheduleReconnect(delayMs: Long? = null) {
        cancelReconnect()
        if (!shouldMaintainLiveConnection()) return
        val delay = delayMs ?: GeminiConnectionRecoveryPolicy.retryDelayMs(reconnectAttempt)
        if (delayMs == null) reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(5)
        VoiceFlowLog.info(this, "Scheduling Gemini Live reconnect in " + delay + "ms.")
        mainHandler.postDelayed(reconnectRunnable, delay)
    }

    private fun closeLiveSession() {
        cancelIdleClose()
        cancelReconnect()
        connectionGeneration += 1
        try { transcriber?.cancel() } catch (_: Exception) { }
        transcriber = null
        connectionConnecting = false
        pendingStartRequested = false
        rotateAfterCurrentTurn = false
        reconnectAttempt = 0
        lastUserActivityAtMs = 0L
    }

    private fun keepConnectionWarm(): Boolean =
        getSharedPreferences("voiceflow", Context.MODE_PRIVATE)
            .getBoolean("keep_connection_warm", true)

    private fun stopEverything(startId: Int? = null) {
        serviceStopping = true
        pendingStartRequested = false
        recording = false
        processing = false
        try { recorder?.cancel() } catch (_: Exception) { }
        recorder = null
        closeLiveSession()
        finishAndStop(startId)
    }

    private fun finishAndStop(startId: Int? = null) {
        serviceStopping = true
        getSharedPreferences("voiceflow", Context.MODE_PRIVATE)
            .edit().putBoolean("overlay_enabled", false).apply()
        try { recorder?.cancel() } catch (_: Exception) { }
        recorder = null
        closeLiveSession()
        recording = false
        processing = false
        hideOverlay()
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (startId != null) stopSelf(startId) else stopSelf()
        VoiceFlowLog.info(this, "Gemini Live floating service stopped.")
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "VoiceFlow microphone", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopService = PendingIntent.getService(
            this,
            2,
            Intent(this, VoiceFlowOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder.setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Ajmat VoiceFlow is ON")
            .setContentText("Tap the floating mic to start and stop dictation.")
            .setContentIntent(openApp)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    android.R.drawable.ic_media_pause,
                    "Turn off",
                    stopService
                ).build()
            )
            .build()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        val enabled = getSharedPreferences("voiceflow", Context.MODE_PRIVATE)
            .getBoolean("overlay_enabled", false)
        if (VoiceFlowServiceStartPolicy.shouldKeepRunningAfterTaskRemoved(enabled)) {
            VoiceFlowLog.info(this, "App task removed; keeping the foreground VoiceFlow service and Gemini connection active.")
        } else {
            VoiceFlowLog.info(this, "App task removed while VoiceFlow was already OFF.")
            stopEverything()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        serviceStopping = true
        if (activeInstance === this) activeInstance = null
        mainHandler.removeCallbacksAndMessages(null)
        try { recorder?.cancel() } catch (_: Exception) { }
        recorder = null
        closeLiveSession()
        worker.shutdownNow()
        hideOverlay()
        stopForeground(STOP_FOREGROUND_REMOVE)
        windowManager = null
        VoiceFlowLog.info(this, "Gemini Live floating service destroyed; overlay callbacks cleared.")
        super.onDestroy()
    }
}
