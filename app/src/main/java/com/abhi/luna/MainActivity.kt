package com.abhi.luna

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

// The screen you see when you open Luna.
// It asks for permissions and starts/stops the background service (LunaService).
class MainActivity : Activity() {

    private lateinit var info: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0B0B0F"))
            fitsSystemWindows = true
            setPadding(48, 48, 48, 48)
        }

        val title = TextView(this).apply {
            text = "LUNA"
            textSize = 48f
            setTextColor(Color.parseColor("#FFD400"))
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
        }

        info = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#8A8A99"))
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setPadding(0, 32, 0, 32)
        }

        val startButton = Button(this).apply {
            text = "START LUNA"
            setOnClickListener { startLuna() }
        }

        val stopButton = Button(this).apply {
            text = "STOP LUNA"
            setOnClickListener {
                stopService(Intent(this@MainActivity, LunaService::class.java))
            }
        }

        root.addView(title)
        root.addView(info)
        root.addView(startButton)
        root.addView(stopButton)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshInfo()
    }

    // A quick self-check so you can see what is missing without reading logs.
    private fun refreshInfo() {
        val modelOk = (assets.list("model")?.size ?: 0) > 0
        val last = getSharedPreferences("luna", MODE_PRIVATE).getString("last_command", "") ?: ""
        info.text = "phase 3: wake word + command\n\n" +
            "speech model: ${if (modelOk) "inside app" else "MISSING"}\n\n" +
            "last command heard:\n${if (last.isEmpty()) "(none yet)" else last}"
    }

    private fun startLuna() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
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
        startForegroundService(Intent(this, LunaService::class.java))
    }
}
