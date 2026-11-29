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
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.ajmat.voiceflow.MainActivity
import com.ajmat.voiceflow.accessibility.VoiceFlowAccessibilityService
import com.ajmat.voiceflow.audio.AudioRecorder
import com.ajmat.voiceflow.logging.VoiceFlowLog
import com.ajmat.voiceflow.speech.GeminiLiveTranscriber
import java.io.File
import java.util.concurrent.Executors

class VoiceFlowOverlayService : Service() {
    companion object {
        const val ACTION_STOP = "com.ajmat.voiceflow.action.STOP_OVERLAY"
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
    private val worker = Executors.newCachedThreadPool()
    private var windowManager: WindowManager? = null
    private var overlayView: LinearLayout? = null
    private var statusView: TextView? = null
    private var startStopButton: Button? = null
    private var cancelButton: Button? = null
    private var pasteButton: Button? = null
    @Volatile private var recorder: AudioRecorder? = null
    @Volatile private var transcriber: GeminiLiveTranscriber? = null
    @Volatile private var recording = false
    @Volatile private var processing = false
    @Volatile private var cancellationRequested = false
    private var lastTranscript = ""

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        createNotificationChannel()
        VoiceFlowLog.info(this, "Gemini Live floating service created.")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            getSharedPreferences("voiceflow", Context.MODE_PRIVATE).edit().putBoolean("overlay_enabled", false).apply()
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
            } else startForeground(NOTIFICATION_ID, buildNotification())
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
        showOverlay()
        VoiceFlowAccessibilityService.instance?.refreshKeyboardState()
        return START_STICKY
    }

    private fun showOverlay() {
        if (overlayView != null) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
            setBackgroundColor(0xEE172B2A.toInt())
            elevation = dp(12).toFloat()
        }
        statusView = TextView(this).apply {
            text = "READY"
            textSize = 10f
            setTextColor(0xFFFFFFFF.toInt())
            maxLines = 1
            setPadding(dp(4), 0, dp(4), 0)
        }
        startStopButton = Button(this).apply {
            text = "🎙"
            contentDescription = "Start Gemini Live voice typing"
            textSize = 17f
            minWidth = dp(48)
            isAllCaps = false
            setPadding(0, 0, 0, 0)
            setOnClickListener { if (recording) stopAndTranscribe() else startRecording() }
        }
        cancelButton = Button(this).apply {
            text = "×"
            contentDescription = "Cancel or hide VoiceFlow"
            minWidth = dp(38)
            isAllCaps = false
            setPadding(0, 0, 0, 0)
            setOnClickListener {
                when {
                    processing -> cancelTranscription()
                    recording -> cancelTranscription()
                    else -> hideOverlay()
                }
            }
        }
        pasteButton = Button(this).apply {
            text = "✓"
            contentDescription = "Finish recording and insert transcript"
            minWidth = dp(38)
            isAllCaps = false
            setPadding(0, 0, 0, 0)
            setOnClickListener {
                when {
                    recording -> stopAndTranscribe()
                    lastTranscript.isNotBlank() -> pasteTranscript()
                    else -> startRecording()
                }
            }
        }
        panel.addView(statusView, LinearLayout.LayoutParams(dp(48), dp(36)))
        panel.addView(startStopButton, LinearLayout.LayoutParams(dp(48), dp(42)))
        panel.addView(cancelButton, LinearLayout.LayoutParams(dp(38), dp(42)))
        panel.addView(pasteButton, LinearLayout.LayoutParams(dp(38), dp(42)))
        overlayView = panel

        val layout = WindowManager.LayoutParams(
            dp(184),
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(10)
            y = dp(180)
        }

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        statusView?.setOnTouchListener { _, event ->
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
                    if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > dp(4)) moved = true
                    if (moved) {
                        layout.x = (startX - dx).coerceAtLeast(0)
                        layout.y = (startY + dy).coerceAtLeast(0)
                        try { windowManager?.updateViewLayout(panel, layout) } catch (_: Exception) { }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> true
                else -> false
            }
        }

        try {
            windowManager?.addView(panel, layout)
            VoiceFlowLog.info(this, "Compact draggable Gemini Live control attached.")
        } catch (error: Exception) {
            overlayView = null
            VoiceFlowLog.error(this, "Unable to attach floating voice control.", error)
            finishAndStop()
        }
    }

    private fun hideOverlay() {
        try { overlayView?.let { windowManager?.removeView(it) } } catch (_: Exception) { }
        overlayView = null
        statusView = null
        startStopButton = null
        cancelButton = null
        pasteButton = null
    }

    private fun startRecording() {
        if (recording || processing) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            setStatus("MIC PERMISSION")
            Toast.makeText(this, "Allow microphone permission in Ajmat VoiceFlow.", Toast.LENGTH_LONG).show()
            return
        }

        cancellationRequested = false
        processing = true
        startStopButton?.isEnabled = false
        cancelButton?.isEnabled = true
        pasteButton?.isEnabled = false
        setStatus("CONNECT")
        val language = getSharedPreferences("voiceflow", Context.MODE_PRIVATE).getString("language", "auto") ?: "auto"
        VoiceFlowLog.info(this, "Starting Gemini Live connection; language=" + language + ".")

        worker.execute {
            var session: GeminiLiveTranscriber? = null
            var newRecorder: AudioRecorder? = null
            try {
                val liveSession = GeminiLiveTranscriber(language) {
                    mainHandler.post { if (recording) setStatus("HEARING") }
                }
                session = liveSession
                transcriber = liveSession
                liveSession.connect()
                if (cancellationRequested) {
                    liveSession.cancel()
                    return@execute
                }
                newRecorder = AudioRecorder(this)
                newRecorder.start { pcm -> liveSession.sendPcmChunk(pcm) }
                if (cancellationRequested) {
                    newRecorder.cancel()
                    session.cancel()
                    return@execute
                }
                recorder = newRecorder
                mainHandler.post {
                    if (cancellationRequested) return@post
                    processing = false
                    recording = true
                    lastTranscript = ""
                    startStopButton?.isEnabled = true
                    startStopButton?.text = "■"
                    cancelButton?.isEnabled = true
                    pasteButton?.isEnabled = true
                    setStatus("LISTEN")
                    VoiceFlowLog.info(this, "Gemini Live is connected; microphone is streaming.")
                }
            } catch (error: Exception) {
                newRecorder?.cancel()
                session?.cancel()
                transcriber = null
                recorder = null
                mainHandler.post {
                    processing = false
                    recording = false
                    startStopButton?.isEnabled = true
                    startStopButton?.text = "🎙"
                    cancelButton?.isEnabled = true
                    pasteButton?.isEnabled = lastTranscript.isNotBlank()
                    setStatus("ERROR")
                    VoiceFlowLog.error(this, "Could not start Gemini Live capture.", error)
                    Toast.makeText(this, "VoiceFlow: " + (error.message ?: "Gemini connection failed"), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun stopAndTranscribe() {
        if (!recording || processing) return
        recording = false
        processing = true
        startStopButton?.isEnabled = false
        startStopButton?.text = "…"
        cancelButton?.isEnabled = true
        pasteButton?.isEnabled = false
        setStatus("FINAL")
        val activeRecorder = recorder
        val activeSession = transcriber
        VoiceFlowLog.info(this, "User ended dictation; waiting for Gemini final transcript.")

        worker.execute {
            var audioFile: File? = null
            try {
                audioFile = activeRecorder?.stop()
                val text = activeSession?.finish() ?: throw IllegalStateException("Gemini Live session was lost.")
                audioFile?.delete()
                recorder = null
                transcriber = null
                mainHandler.post {
                    processing = false
                    lastTranscript = text
                    startStopButton?.isEnabled = true
                    startStopButton?.text = "🎙"
                    cancelButton?.isEnabled = true
                    pasteButton?.isEnabled = true
                    setClipboard(text)
                    setStatus("DONE")
                    tryAutoPaste()
                }
            } catch (error: Exception) {
                audioFile?.delete()
                activeSession?.cancel()
                recorder = null
                transcriber = null
                mainHandler.post {
                    processing = false
                    startStopButton?.isEnabled = true
                    startStopButton?.text = "🎙"
                    cancelButton?.isEnabled = true
                    pasteButton?.isEnabled = lastTranscript.isNotBlank()
                    setStatus("ERROR")
                    VoiceFlowLog.error(this, "Gemini Live final transcription failed.", error)
                    Toast.makeText(this, "VoiceFlow: " + (error.message ?: "Transcription failed"), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun cancelTranscription() {
        if (!processing && !recording) {
            hideOverlay()
            return
        }
        cancellationRequested = true
        recording = false
        processing = false
        try { recorder?.cancel() } catch (_: Exception) { }
        recorder = null
        try { transcriber?.cancel() } catch (_: Exception) { }
        transcriber = null
        startStopButton?.isEnabled = true
        startStopButton?.text = "🎙"
        cancelButton?.isEnabled = true
        pasteButton?.isEnabled = lastTranscript.isNotBlank()
        setStatus("CANCEL")
        VoiceFlowLog.warn(this, "Gemini Live dictation cancelled by user.")
    }

    private fun tryAutoPaste() {
        val service = VoiceFlowAccessibilityService.instance ?: return
        if (service.pasteIntoFocusedField()) {
            pasteButton?.isEnabled = false
            setStatus("PASTED")
        } else {
            setStatus("DONE")
        }
    }

    private fun pasteTranscript() {
        if (lastTranscript.isBlank()) return
        setClipboard(lastTranscript)
        val service = VoiceFlowAccessibilityService.instance
        if (service == null || !service.pasteIntoFocusedField()) {
            Toast.makeText(this, "Transcript copied. Paste it with Samsung Keyboard.", Toast.LENGTH_SHORT).show()
        } else {
            pasteButton?.isEnabled = false
            setStatus("PASTED")
        }
    }

    private fun setClipboard(text: String) {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Ajmat VoiceFlow", text))
        VoiceFlowLog.info(this, "Gemini transcript copied; dictated content withheld from diagnostics.")
    }

    private fun setStatus(value: String) {
        statusView?.text = value
    }

    private fun stopEverything() {
        if (processing || recording) cancelTranscription()
        finishAndStop()
    }

    private fun finishAndStop() {
        getSharedPreferences("voiceflow", Context.MODE_PRIVATE).edit().putBoolean("overlay_enabled", false).apply()
        try { recorder?.cancel() } catch (_: Exception) { }
        try { transcriber?.cancel() } catch (_: Exception) { }
        recorder = null
        transcriber = null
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
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopService = PendingIntent.getService(
            this, 2, Intent(this, VoiceFlowOverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Ajmat VoiceFlow is ready")
            .setContentText("Gemini Live cloud voice typing. Mic runs only after you tap it.")
            .setContentIntent(openApp)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_media_pause, "Stop", stopService).build())
            .build()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        try { recorder?.cancel() } catch (_: Exception) { }
        try { transcriber?.cancel() } catch (_: Exception) { }
        worker.shutdownNow()
        try { overlayView?.let { windowManager?.removeView(it) } } catch (_: Exception) { }
        overlayView = null
        super.onDestroy()
    }
}
