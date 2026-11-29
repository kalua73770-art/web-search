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
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.Toast
import com.ajmat.voiceflow.MainActivity
import com.ajmat.voiceflow.accessibility.VoiceFlowAccessibilityService
import com.ajmat.voiceflow.audio.AudioRecorder
import com.ajmat.voiceflow.logging.VoiceFlowLog
import com.ajmat.voiceflow.speech.GeminiLiveTranscriber
import com.ajmat.voiceflow.speech.GeminiTranscriptFormatter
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
                if (!enabled) return@post
                if (visible) service.showOverlay()
                else if (!service.recording && !service.processing) service.hideOverlay()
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

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        createNotificationChannel()
        VoiceFlowLog.info(this, "Gemini Live floating service created.")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            getSharedPreferences("voiceflow", Context.MODE_PRIVATE)
                .edit().putBoolean("overlay_enabled", false).apply()
            stopEverything()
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
            Toast.makeText(this, "Open VoiceFlow and allow microphone access.", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow Display over other apps for Ajmat VoiceFlow.", Toast.LENGTH_LONG).show()
            finishAndStop()
            return START_NOT_STICKY
        }

        serviceStopping = false
        showOverlay()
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
        if (connectionConnecting) {
            pendingStartRequested = true
            renderState("CONNECT")
            return
        }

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
    private fun warmConnection() {
        if (serviceStopping || connectionConnecting) return
        val existing = transcriber
        if (existing?.isConnected == true) {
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
        renderState("CONNECT")
        val language = getSharedPreferences("voiceflow", Context.MODE_PRIVATE)
            .getString("language", "auto") ?: "auto"
        VoiceFlowLog.info(this, "Opening persistent Gemini Live connection; language=" + language + ".")

        worker.execute {
            var failedSession: GeminiLiveTranscriber? = null
            try {
                val session = GeminiLiveTranscriber(language) {
                    mainHandler.post {
                        if (recording) renderState("HEARING")
                    }
                }
                failedSession = session
                session.connect()
                if (serviceStopping || attempt != connectionGeneration) {
                    session.cancel()
                    return@execute
                }
                transcriber = session
                mainHandler.post {
                    if (attempt != connectionGeneration) return@post
                    connectionConnecting = false
                    if (serviceStopping) return@post
                    VoiceFlowLog.info(this, "Gemini Live warm connection ready for tap-to-talk.")
                    if (pendingStartRequested) {
                        pendingStartRequested = false
                        beginRecordingWithSession(session)
                    } else {
                        renderState("READY")
                    }
                }
            } catch (error: Exception) {
                failedSession?.cancel()
                mainHandler.post {
                    if (attempt != connectionGeneration) return@post
                    connectionConnecting = false
                    pendingStartRequested = false
                    if (!serviceStopping) {
                        renderState("ERROR")
                        VoiceFlowLog.error(this, "Could not prepare the Gemini Live connection.", error)
                        Toast.makeText(
                            this,
                            "VoiceFlow: " + (error.message ?: "Gemini connection failed"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    private fun beginRecordingWithSession(session: GeminiLiveTranscriber) {
        if (serviceStopping || recording || processing) return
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
                        Toast.makeText(
                            this,
                            "VoiceFlow: " + (error.message ?: "Microphone could not start"),
                            Toast.LENGTH_LONG
                        ).show()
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
        val keepOpen = keepConnectionWarm()
        val outputMode = getSharedPreferences("voiceflow", Context.MODE_PRIVATE)
            .getString("language", "auto") ?: "auto"
        VoiceFlowLog.info(this, "User ended dictation; waiting for final Gemini transcript.")

        worker.execute {
            var audioFile: File? = null
            try {
                audioFile = activeRecorder?.stop()
                val rawText = activeSession?.finish(keepSessionOpen = keepOpen)
                    ?: throw IllegalStateException("Gemini Live session was lost.")
                val finalText = GeminiTranscriptFormatter.format(rawText, outputMode)
                audioFile?.delete()
                recorder = null
                if (!keepOpen) transcriber = null

                mainHandler.post {
                    processing = false
                    if (serviceStopping) return@post
                    val helper = VoiceFlowAccessibilityService.instance
                    val insertedDirectly = helper?.insertTextIntoFocusedField(finalText) == true
                    if (insertedDirectly) {
                        // Keep the fast direct-insertion path, but also preserve the
                        // dictated text on the clipboard for reuse or manual pasting.
                        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager)
                            .setPrimaryClip(ClipData.newPlainText("Ajmat VoiceFlow", finalText))
                        renderState("DONE")
                        VoiceFlowLog.info(this, "Transcript inserted directly and copied to clipboard.")
                        Toast.makeText(this, "Text inserted and copied.", Toast.LENGTH_SHORT).show()
                    } else {
                        val pasted = fallbackClipboardPaste(finalText, helper)
                        if (pasted) {
                            renderState("DONE")
                            Toast.makeText(this, "Text pasted using clipboard fallback.", Toast.LENGTH_SHORT).show()
                        } else {
                            renderState("DONE")
                            Toast.makeText(this, "Text copied. Paste it in the text field.", Toast.LENGTH_LONG).show()
                        }
                    }
                    mainHandler.postDelayed({
                        if (!recording && !processing && overlayButton != null) renderState("READY")
                    }, 900)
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
                        Toast.makeText(
                            this,
                            "VoiceFlow: " + (error.message ?: "Transcription failed"),
                            Toast.LENGTH_LONG
                        ).show()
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
        val (symbol, description, color) = when (state) {
            "CONNECT" -> Triple("…", "Connecting to Gemini Live", 0xFFB7791F.toInt())
            "HEARING" -> Triple("■", "Listening. Tap to finish dictation.", 0xFFB83232.toInt())
            "FINAL" -> Triple("…", "Preparing transcript", 0xFFB7791F.toInt())
            "DONE" -> Triple("✓", "Transcript inserted", 0xFF25845A.toInt())
            "ERROR" -> Triple("!", "Connection or transcription error. Tap to retry.", 0xFFB83232.toInt())
            else -> Triple("🎙", "Start VoiceFlow dictation", 0xFF263FBD.toInt())
        }
        button.text = symbol
        button.contentDescription = description
        button.background = circleBackground(color)
        button.isEnabled = state != "FINAL"
    }

    private fun circleBackground(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setStroke(dp(1), 0x55FFFFFF)
    }

    private fun closeLiveSession() {
        connectionGeneration += 1
        try { transcriber?.cancel() } catch (_: Exception) { }
        transcriber = null
        connectionConnecting = false
        pendingStartRequested = false
    }

    private fun keepConnectionWarm(): Boolean =
        getSharedPreferences("voiceflow", Context.MODE_PRIVATE)
            .getBoolean("keep_connection_warm", true)

    private fun stopEverything() {
        serviceStopping = true
        pendingStartRequested = false
        recording = false
        processing = false
        try { recorder?.cancel() } catch (_: Exception) { }
        recorder = null
        closeLiveSession()
        finishAndStop()
    }

    private fun finishAndStop() {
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
        stopSelf()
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

    override fun onDestroy() {
        serviceStopping = true
        if (activeInstance === this) activeInstance = null
        try { recorder?.cancel() } catch (_: Exception) { }
        recorder = null
        try { transcriber?.cancel() } catch (_: Exception) { }
        transcriber = null
        worker.shutdownNow()
        try { overlayButton?.let { windowManager?.removeView(it) } } catch (_: Exception) { }
        overlayButton = null
        super.onDestroy()
    }
}
