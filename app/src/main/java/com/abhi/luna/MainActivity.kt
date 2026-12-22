package com.abhi.luna

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// The screen you see when you open Luna.
// Top: status. Middle: settings for the brain (freellmapi). Bottom: start/stop buttons.
class MainActivity : Activity() {

    private lateinit var info: TextView
    private lateinit var keyInput: EditText
    private lateinit var urlInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var homeInput: EditText
    private lateinit var testInput: EditText

    private val prefs by lazy { getSharedPreferences("luna", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(48, 48, 48, 48)
        }

        val title = TextView(this).apply {
            text = "LUNA"
            textSize = 40f
            setTextColor(Color.parseColor("#FFD400"))
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
        }

        info = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#8A8A99"))
            typeface = Typeface.MONOSPACE
            setPadding(0, 24, 0, 24)
        }

        keyInput = field("freellmapi key (freellmapi-...)").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("api_key", ""))
        }
        urlInput = field("address").apply {
            setText(prefs.getString("base_url", "http://127.0.0.1:3001"))
        }
        modelInput = field("model (auto = let freellmapi choose)").apply {
            setText(prefs.getString("model", "auto"))
        }

        homeInput = field("home city for weather (optional)").apply {
            setText(prefs.getString("home_city", ""))
        }

        val saveButton = Button(this).apply {
            text = "SAVE SETTINGS"
            setOnClickListener {
                saveSettings()
                info.text = "settings saved"
            }
        }

        testInput = field("type a command to test the brain").apply {
            setText("turn on the torch")
        }

        val testButton = Button(this).apply {
            text = "TEST BRAIN"
            setOnClickListener { testBrain() }
        }

        // Opens Android's accessibility list, where you switch Luna on.
        val accessButton = Button(this).apply {
            text = "TURN ON ACCESSIBILITY"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }

        // Android 13+ greys out accessibility for apps you installed yourself.
        // This opens Luna's App info page, where the "Allow restricted settings" option lives.
        val appInfoButton = Button(this).apply {
            text = "OPEN LUNA APP INFO"
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                )
            }
        }

        // Phase 7: choose how Luna listens to commands.
        val engineButton = Button(this).apply {
            text = engineLabel()
            setOnClickListener {
                val now = prefs.getString("engine", "google")
                prefs.edit().putString("engine", if (now == "google") "vosk" else "google").apply()
                text = engineLabel()
                refreshInfo()
            }
        }

        // Phase 8: how picky the wake word is. Strict = fewer false wakes, loose = easier to wake.
        val wakeButton = Button(this).apply {
            text = wakeLabel()
            setOnClickListener {
                val next = when (prefs.getString("wake_sens", "normal")) {
                    "strict" -> "normal"
                    "normal" -> "loose"
                    else -> "strict"
                }
                prefs.edit().putString("wake_sens", next).apply()
                text = wakeLabel()
            }
        }

        // Phase 7: say YES before Luna calls or sends a message (protects against mishearing).
        val confirmButton = Button(this).apply {
            text = confirmLabel()
            setOnClickListener {
                prefs.edit().putBoolean("confirm", !prefs.getBoolean("confirm", true)).apply()
                text = confirmLabel()
            }
        }

        // Phase 7: one-time permission so Luna can change screen brightness.
        val brightnessButton = Button(this).apply {
            text = "ALLOW BRIGHTNESS CONTROL"
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))
                )
            }
        }

        // Talk without the wake word (also a "Talk now" button in the Luna notification).
        val talkButton = Button(this).apply {
            text = "TALK NOW (no wake word)"
            setOnClickListener {
                startForegroundService(
                    Intent(this@MainActivity, LunaService::class.java).setAction(LunaService.ACTION_TALK)
                )
            }
        }

        val startButton = Button(this).apply {
            text = "START LUNA"
            setOnClickListener { startLuna() }
        }

        val stopButton = Button(this).apply {
            text = "STOP LUNA"
            setOnClickListener {
                Reliability.setWanted(this@MainActivity, false) // you chose to stop: no reboot reminder
                stopService(Intent(this@MainActivity, LunaService::class.java))
            }
        }

        // Phase 6: lets Android know it must not freeze Luna to save battery.
        val batteryButton = Button(this).apply {
            text = "ALLOW LUNA IN BACKGROUND"
            setOnClickListener {
                Reliability.requestBatteryExemption(this@MainActivity)
            }
        }

        root.addView(title)
        root.addView(info)
        root.addView(keyInput)
        root.addView(urlInput)
        root.addView(modelInput)
        root.addView(homeInput)
        root.addView(saveButton)
        root.addView(testInput)
        root.addView(testButton)
        root.addView(appInfoButton)
        root.addView(accessButton)
        root.addView(batteryButton)
        root.addView(engineButton)
        root.addView(wakeButton)
        root.addView(confirmButton)
        root.addView(brightnessButton)
        root.addView(talkButton)
        root.addView(startButton)
        root.addView(stopButton)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B0B0F"))
            fitsSystemWindows = true
            addView(root)
        }
        setContentView(scroll)
    }

    private fun heardInfo(): String {
        val t = prefs.getString("wake_heard", "") ?: ""
        val at = prefs.getLong("wake_heard_time", 0L)
        if (t.isEmpty() || at == 0L) return "nothing yet (is Luna started?)"
        val secs = (System.currentTimeMillis() - at) / 1000
        return "\"$t\" ${secs}s ago"
    }

    private fun confirmLabel() =
        "CONFIRM CALLS/MESSAGES: " + (if (prefs.getBoolean("confirm", true)) "ON" else "OFF") + " (tap to change)"

    private fun wakeLabel() =
        "WAKE WORD: " + (prefs.getString("wake_sens", "normal") ?: "normal").uppercase() + " (tap to change)"

    private fun engineLabel() =
        if (prefs.getString("engine", "google") == "google") "LISTENING: GOOGLE (accurate, needs internet)"
        else "LISTENING: VOSK (offline, less accurate)"

    // A dark-styled text box.
    private fun field(hintText: String) = EditText(this).apply {
        hint = hintText
        setTextColor(Color.WHITE)
        setHintTextColor(Color.parseColor("#5A5A66"))
        typeface = Typeface.MONOSPACE
        textSize = 14f
        isSingleLine = true
    }

    override fun onResume() {
        super.onResume()
        refreshInfo()
        // Opened by tapping the "Luna is asleep" notification after a reboot: start Luna now.
        if (intent?.getBooleanExtra("autostart", false) == true) {
            intent.removeExtra("autostart")
            startLuna()
        }
    }

    private fun saveSettings() {
        prefs.edit()
            .putString("api_key", keyInput.text.toString().trim())
            .putString("base_url", urlInput.text.toString().trim())
            .putString("model", modelInput.text.toString().trim().ifEmpty { "auto" })
            .putString("home_city", homeInput.text.toString().trim())
            .apply()
    }

    // Sends the typed text to the brain and shows the answer + how long it took.
    private fun testBrain() {
        saveSettings()
        info.text = "asking the brain..."
        val text = testInput.text.toString()
        Thread {
            val result = try {
                val a = Brain.askWithPrefs(this, text)
                "action: ${a.action}\nparams: ${a.params}\ntime: ${a.millis} ms"
            } catch (e: Exception) {
                "ERROR: ${e.message}"
            }
            runOnUiThread { info.text = result }
        }.start()
    }

    // A quick self-check so you can see what is going on without reading logs.
    private fun refreshInfo() {
        val modelOk = (assets.list("model")?.size ?: 0) > 0
        val lastCmd = prefs.getString("last_command", "") ?: ""
        val lastAct = prefs.getString("last_action", "") ?: ""
        val accessOn = LunaAccessibilityService.instance != null
        info.text = "phase 7: more abilities\n\n" +
            "speech model: ${if (modelOk) "inside app" else "MISSING"}\n" +
            "key saved: ${if ((prefs.getString("api_key", "") ?: "").isEmpty()) "NO" else "yes"}\n" +
            "accessibility: ${if (accessOn) "ON" else "off (needed to open apps)"}\n" +
            "command listening: ${if (prefs.getString("engine", "google") == "google") "Google (en-IN)" else "Vosk offline"}\n" +
            "background allowed: ${if (Reliability.isBatteryExempt(this)) "yes" else "NO (tap ALLOW LUNA IN BACKGROUND)"}\n\n" +
            "wake engine heard: ${heardInfo()}\n" +
            "last wake check:\n${prefs.getString("wake_debug", "(none yet)")}\n" +
            "last other word heard: ${prefs.getString("wake_other", "(none)")}\n\n" +
            "last answer:\n${prefs.getString("last_answer", "(none yet)")}\n\n" +
            "last command heard:\n${if (lastCmd.isEmpty()) "(none yet)" else lastCmd}\n\n" +
            "brain answered:\n${if (lastAct.isEmpty()) "(none yet)" else lastAct}"
    }

    private fun startLuna() {
        saveSettings()
        // Microphone is essential. The rest are for the things Luna can do
        // (contacts, calls, SMS). If you deny one, only that ability stops working.
        val needed = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR
        )
        if (Build.VERSION.SDK_INT >= 33) needed.add(Manifest.permission.POST_NOTIFICATIONS)

        val missing = needed.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            launchService()
        } else {
            requestPermissions(missing.toTypedArray(), 1)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // The microphone is essential. Notifications are optional.
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            launchService()
        } else {
            info.text = "Microphone permission was denied.\nLuna cannot hear you without it."
        }
    }

    private fun launchService() {
        Reliability.setWanted(this, true) // remember Luna should be on (used after reboot)
        startForegroundService(Intent(this, LunaService::class.java))
    }
}
