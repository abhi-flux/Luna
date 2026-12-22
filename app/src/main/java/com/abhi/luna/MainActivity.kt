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

// The screen you see when you open Alfred.
// Top: status. Middle: settings for the brain (freellmapi). Bottom: start/stop buttons.
class MainActivity : Activity() {

    private lateinit var info: TextView
    private lateinit var keyInput: EditText
    private lateinit var urlInput: EditText
    private lateinit var modelInput: EditText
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
            text = "ALFRED"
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

        // Opens Android's accessibility list, where you switch Alfred on.
        val accessButton = Button(this).apply {
            text = "TURN ON ACCESSIBILITY"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }

        // Android 13+ greys out accessibility for apps you installed yourself.
        // This opens Alfred's App info page, where the "Allow restricted settings" option lives.
        val appInfoButton = Button(this).apply {
            text = "OPEN ALFRED APP INFO"
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                )
            }
        }

        // Phase 7: choose how Alfred listens to commands.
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

        // Which name wakes the assistant. Press STOP then START after changing it.
        val nameButton = Button(this).apply {
            text = nameLabel()
            setOnClickListener {
                val next = if (prefs.getString("wake_word", "alfred") == "alfred") "luna" else "alfred"
                prefs.edit().putString("wake_word", next).apply()
                text = nameLabel()
                info.text = "Wake word changed. Press STOP then START so it takes effect."
            }
        }

        val startButton = Button(this).apply {
            text = "START ALFRED"
            setOnClickListener { startLuna() }
        }

        val stopButton = Button(this).apply {
            text = "STOP ALFRED"
            setOnClickListener {
                Reliability.setWanted(this@MainActivity, false) // you chose to stop: no reboot reminder
                stopService(Intent(this@MainActivity, LunaService::class.java))
            }
        }

        // Phase 6: lets Android know it must not freeze Alfred to save battery.
        val batteryButton = Button(this).apply {
            text = "ALLOW ALFRED IN BACKGROUND"
            setOnClickListener {
                Reliability.requestBatteryExemption(this@MainActivity)
            }
        }

        root.addView(title)
        root.addView(info)
        root.addView(keyInput)
        root.addView(urlInput)
        root.addView(modelInput)
        root.addView(saveButton)
        root.addView(testInput)
        root.addView(testButton)
        root.addView(appInfoButton)
        root.addView(accessButton)
        root.addView(batteryButton)
        root.addView(engineButton)
        root.addView(nameButton)
        root.addView(wakeButton)
        root.addView(startButton)
        root.addView(stopButton)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B0B0F"))
            fitsSystemWindows = true
            addView(root)
        }
        setContentView(scroll)
    }

    private fun nameLabel() =
        "WAKE NAME: " + (prefs.getString("wake_word", "alfred") ?: "alfred").uppercase() + " (tap to switch)"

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
        // Opened by tapping the "Alfred is asleep" notification after a reboot: start Alfred now.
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
        info.text = "phase 6: reliability\n\n" +
            "speech model: ${if (modelOk) "inside app" else "MISSING"}\n" +
            "key saved: ${if ((prefs.getString("api_key", "") ?: "").isEmpty()) "NO" else "yes"}\n" +
            "accessibility: ${if (accessOn) "ON" else "off (needed to open apps)"}\n" +
            "command listening: ${if (prefs.getString("engine", "google") == "google") "Google (en-IN)" else "Vosk offline"}\n" +
            "background allowed: ${if (Reliability.isBatteryExempt(this)) "yes" else "NO (tap ALLOW ALFRED IN BACKGROUND)"}\n\n" +
            "last wake check:\n${prefs.getString("wake_debug", "(none yet)")}\n" +
            "last other word heard: ${prefs.getString("wake_other", "(none)")}\n\n" +
            "last command heard:\n${if (lastCmd.isEmpty()) "(none yet)" else lastCmd}\n\n" +
            "brain answered:\n${if (lastAct.isEmpty()) "(none yet)" else lastAct}"
    }

    private fun startLuna() {
        saveSettings()
        // Microphone is essential. The rest are for the things Alfred can do
        // (contacts, calls, SMS). If you deny one, only that ability stops working.
        val needed = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.SEND_SMS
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
            info.text = "Microphone permission was denied.\nAlfred cannot hear you without it."
        }
    }

    private fun launchService() {
        Reliability.setWanted(this, true) // remember Alfred should be on (used after reboot)
        startForegroundService(Intent(this, LunaService::class.java))
    }
}
