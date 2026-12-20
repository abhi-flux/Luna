package com.abhi.luna

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

// This is the screen you see when you open Luna.
// For Phase 1 it only shows text. The real work (listening, actions) comes later.
class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // A vertical box that fills the screen, dark background.
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0B0B0F"))
            fitsSystemWindows = true
        }

        val title = TextView(this).apply {
            text = "LUNA"
            textSize = 48f
            setTextColor(Color.parseColor("#FFD400")) // bat-signal yellow
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
        }

        val subtitle = TextView(this).apply {
            text = "online  |  phase 1"
            textSize = 16f
            setTextColor(Color.parseColor("#8A8A99"))
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
        }

        root.addView(title)
        root.addView(subtitle)
        setContentView(root)
    }
}
