package com.ajmat.voiceflow

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import com.ajmat.voiceflow.logging.VoiceFlowLog
import com.ajmat.voiceflow.overlay.VoiceFlowOverlayService
import com.ajmat.voiceflow.overlay.VoiceFlowServiceStartPolicy
import com.ajmat.voiceflow.speech.VoiceFlowEndpoints
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {
    private val preferences by lazy { getSharedPreferences("voiceflow", MODE_PRIVATE) }
    private lateinit var permissionStatus: TextView
    private lateinit var cloudStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        VoiceFlowLog.installCrashHandler(applicationContext)
        clearUserRequestedStopState()
        migrateOfflineModelCache()
        VoiceFlowLog.info(this, "Ajmat VoiceFlow " + BuildConfig.VERSION_NAME + " settings opened.")
        buildScreen()
        requestPermissionsIfNeeded()
        updatePermissionStatus()
        checkCloudStatus()
    }

    override fun onResume() {
        super.onResume()
        if (::permissionStatus.isInitialized) updatePermissionStatus()
    }

    private fun buildScreen() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(22), dp(20), dp(28))
        }
        val scroll = ScrollView(this).apply { addView(content) }

        content.addView(label("Ajmat VoiceFlow", 27f, true))
        content.addView(label(
            "Gemini Live voice typing. Keep Samsung Keyboard as your normal keyboard.",
            15f,
            false
        ))
        content.addView(space(14))

        content.addView(label("Gemini Live", 19f, true))
        cloudStatus = label("Checking cloud connection…", 13f, false)
        content.addView(cloudStatus)
        content.addView(button("Check Gemini cloud connection").apply {
            setOnClickListener { checkCloudStatus() }
        })

        content.addView(label("Output language", 14f, true))
        val languagePicker = Spinner(this)
        languagePicker.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            listOf(
                "Auto detect · original script",
                "Hindi · देवनागरी",
                "English",
                "Hinglish · हिंदी बोलें, English letters"
            )
        )
        val savedLanguage = preferences.getString("language", "auto")
        languagePicker.setSelection(
            when (savedLanguage) {
                "hi" -> 1
                "en" -> 2
                "hinglish" -> 3
                else -> 0
            }
        )
        languagePicker.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val language = when (position) {
                    1 -> "hi"
                    2 -> "en"
                    3 -> "hinglish"
                    else -> "auto"
                }
                val previous = preferences.getString("language", "auto")
                preferences.edit().putString("language", language).apply()
                if (previous != language) reconnectRunningService()
            }
        }
        content.addView(languagePicker)
        content.addView(label(
            "Hinglish mode lets Gemini auto-detect mixed Hindi-English speech, then converts Devanagari parts to Roman letters. Roman spelling is best-effort.",
            12f,
            false
        ))

        content.addView(space(12))
        content.addView(label("Quick voice control", 19f, true))
        content.addView(label(
            "Turn VoiceFlow ON once. Then, wherever the keyboard is open, tap the small floating mic to start speaking and tap it again to insert the finished text.",
            14f,
            false
        ))

        val keepWarm = CheckBox(this).apply {
            text = "Keep Gemini connected while VoiceFlow is ON"
            textSize = 14f
            setTextColor(0xFF182B2A.toInt())
            isChecked = preferences.getBoolean("keep_connection_warm", true)
            setOnCheckedChangeListener { _, enabled ->
                preferences.edit().putBoolean("keep_connection_warm", enabled).apply()
                reconnectRunningService()
            }
        }
        content.addView(keepWarm)
        content.addView(label(
            "When enabled, VoiceFlow reuses one Gemini Live session, resumes it before Google closes the 10-minute WebSocket, and closes it after 10 minutes without dictation. A later tap opens a fresh session.",
            12f,
            false
        ))

        permissionStatus = label("", 13f, false)
        content.addView(permissionStatus)
        content.addView(button("TURN VOICEFLOW ON").apply {
            setOnClickListener { startOverlay() }
        })
        content.addView(button("Turn VoiceFlow OFF").apply {
            setOnClickListener {
                preferences.edit().putBoolean("overlay_enabled", false).apply()
                VoiceFlowLog.info(this@MainActivity, "User requested VoiceFlow OFF.")
                try {
                    startService(
                        Intent(this@MainActivity, VoiceFlowOverlayService::class.java)
                            .setAction(VoiceFlowOverlayService.ACTION_STOP)
                    )
                } catch (error: Exception) {
                    VoiceFlowLog.error(this@MainActivity, "Could not disable VoiceFlow.", error)
                }
            }
        })
        content.addView(button("Allow Display over other apps").apply {
            setOnClickListener { openOverlayPermissionSettings() }
        })

        content.addView(space(16))
        content.addView(label("Keyboard insertion helper", 19f, true))
        content.addView(label(
            "Enable Ajmat VoiceFlow in Android Accessibility settings. It detects the keyboard and inserts text into the focused field. It reads only that active field momentarily to preserve text around the cursor; it does not save or send the existing field content. Clipboard is used only as a fallback when direct insertion is unavailable.",
            13f,
            false
        ))
        content.addView(button("Open Accessibility settings").apply {
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        content.addView(button("Open App info — Allow restricted settings").apply {
            setOnClickListener {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + packageName)
                    )
                )
            }
        })

        content.addView(space(16))
        content.addView(label("Optional Android voice provider", 18f, true))
        content.addView(label(
            "Samsung Keyboard may or may not expose third-party voice providers. The floating VoiceFlow button is the primary method.",
            13f,
            false
        ))
        content.addView(button("Open system Voice Input settings").apply {
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            }
        })

        content.addView(space(16))
        content.addView(label("Diagnostics", 18f, true))
        content.addView(label(
            "Local logs contain connection status, timings, audio byte counts and errors. Spoken words and microphone audio are not written to logs.",
            13f,
            false
        ))
        content.addView(button("View logs and diagnostics").apply {
            setOnClickListener { showLogs() }
        })
        content.addView(button("Copy diagnostic logs").apply {
            setOnClickListener {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(
                    ClipData.newPlainText(
                        "Ajmat VoiceFlow diagnostics",
                        VoiceFlowLog.read(this@MainActivity)
                    )
                )
            }
        })
        content.addView(button("Clear diagnostic logs").apply {
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Clear logs?")
                    .setMessage("This removes the local diagnostic history.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ ->
                        VoiceFlowLog.clear(this@MainActivity)
                    }
                    .show()
            }
        })

        content.addView(space(14))
        content.addView(label(
            "Network required: audio is streamed to Google Gemini Live while you dictate. The long-lived Gemini API key stays on the Vercel server; this app receives a short-lived session token.",
            12f,
            false
        ))
        setContentView(scroll)
    }

    private fun reconnectRunningService() {
        if (!preferences.getBoolean("overlay_enabled", false)) return
        try {
            startService(
                Intent(this, VoiceFlowOverlayService::class.java)
                    .setAction(VoiceFlowOverlayService.ACTION_RECONNECT)
            )
        } catch (error: Exception) {
            VoiceFlowLog.error(this, "Could not apply VoiceFlow settings to the live connection.", error)
        }
    }

    /**
     * Android's Active apps > Stop terminates the whole process without calling
     * Service.onTaskRemoved(). Clear only the stale persisted ON flag for that
     * specific user-requested process exit; crashes and ordinary restarts remain sticky.
     */
    private fun clearUserRequestedStopState() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            val manager = getSystemService(ActivityManager::class.java) ?: return
            val lastExit = manager.getHistoricalProcessExitReasons(packageName, 0, 1)
                .firstOrNull() ?: return
            val handledTimestamp = preferences.getLong("handled_user_stop_exit_timestamp", 0L)
            val shouldClear = VoiceFlowServiceStartPolicy.shouldClearOverlayEnabledAfterExit(
                exitReason = lastExit.reason,
                userRequestedStopReason = ApplicationExitInfo.REASON_USER_REQUESTED,
                exitTimestampMs = lastExit.timestamp,
                handledExitTimestampMs = handledTimestamp
            )
            if (shouldClear) {
                preferences.edit()
                    .putBoolean("overlay_enabled", false)
                    .putLong("handled_user_stop_exit_timestamp", lastExit.timestamp)
                    .apply()
                VoiceFlowLog.info(
                    this,
                    "Android reported a user-requested app stop; cleared stale VoiceFlow ON state."
                )
            }
        } catch (error: Exception) {
            VoiceFlowLog.warn(
                this,
                "Could not inspect the previous app exit reason: " + (error.message ?: "unknown error")
            )
        }
    }

    private fun migrateOfflineModelCache() {
        if (preferences.getBoolean("cloud_only_migration_140", false)) return
        val modelsDirectory = File(filesDir, "models")
        val removed = !modelsDirectory.exists() || modelsDirectory.deleteRecursively()
        if (removed) {
            preferences.edit().putBoolean("cloud_only_migration_140", true).apply()
            VoiceFlowLog.info(this, "Cloud-only upgrade removed old local Whisper model cache.")
        } else {
            VoiceFlowLog.warn(this, "Old offline model cache could not be fully removed; it is not used by VoiceFlow.")
        }
    }

    private fun startOverlay() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7001)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            openOverlayPermissionSettings()
            return
        }
        preferences.edit().putBoolean("overlay_enabled", true).apply()
        try {
            val intent = Intent(this, VoiceFlowOverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            VoiceFlowLog.info(this, "User enabled VoiceFlow and requested the persistent Gemini connection.")
        } catch (error: Exception) {
            VoiceFlowLog.error(this, "Unable to start VoiceFlow.", error)
        }
    }

    private fun checkCloudStatus() {
        cloudStatus.text = "Checking VoiceFlow gateway…"
        Thread {
            var lastError: Exception? = null
            for (endpoint in VoiceFlowEndpoints.healthEndpoints) {
                var connection: HttpURLConnection? = null
                try {
                    connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 6_000
                        readTimeout = 6_000
                    }
                    val status = connection.responseCode
                    if (status !in 200..299) throw java.io.IOException("HTTP $status")
                    val response = connection.inputStream.bufferedReader().use { it.readText() }
                    val configured = org.json.JSONObject(response).optBoolean("configured")
                    val route = if (endpoint.contains("workers.dev")) "Cloudflare gateway" else "Vercel backup"
                    runOnUiThread {
                        cloudStatus.text = when {
                            configured -> "Cloud ready · $route connected · Gemini API key detected."
                            else -> "Server online · Gemini API key still needs to be added."
                        }
                    }
                    return@Thread
                } catch (error: Exception) {
                    lastError = error
                } finally {
                    connection?.disconnect()
                }
            }
            runOnUiThread {
                cloudStatus.text = "Connection failed on gateway and backup: " +
                    (lastError?.message ?: "network unavailable")
            }
        }.start()
    }

    private fun openOverlayPermissionSettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + packageName)
                )
            )
        } catch (error: Exception) {
            VoiceFlowLog.error(this, "Could not open overlay permission settings.", error)
        }
    }

    private fun updatePermissionStatus() {
        if (!::permissionStatus.isInitialized) return
        val microphone = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val overlay = Settings.canDrawOverlays(this)
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val expected = packageName + "/com.ajmat.voiceflow.accessibility.VoiceFlowAccessibilityService"
        val helper = enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
        permissionStatus.text = "Microphone: " + (if (microphone) "allowed" else "not allowed") +
            " · Overlay: " + (if (overlay) "allowed" else "not allowed") +
            " · Keyboard helper: " + (if (helper) "enabled" else "not enabled")
    }

    private fun requestPermissionsIfNeeded() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7001)
        }
    }

    private fun showLogs() {
        val text = TextView(this).apply {
            this.text = VoiceFlowLog.read(this@MainActivity)
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val scroll = ScrollView(this).apply {
            addView(text)
            layoutParams = LinearLayout.LayoutParams(-1, dp(440))
        }
        AlertDialog.Builder(this)
            .setTitle("VoiceFlow diagnostics")
            .setView(scroll)
            .setPositiveButton("Close", null)
            .setNeutralButton("Copy") { _, _ ->
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("VoiceFlow logs", text.text))
            }
            .show()
    }

    private fun label(text: String, size: Float, bold: Boolean) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(0xFF182B2A.toInt())
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(5), 0, dp(5))
    }

    private fun button(text: String) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setPadding(dp(12), dp(6), dp(12), dp(6))
    }

    private fun space(height: Int) = TextView(this).apply { this.height = dp(height) }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
