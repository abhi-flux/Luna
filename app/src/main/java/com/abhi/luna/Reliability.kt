package com.abhi.luna

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

// Small helper for Stage 6: battery exemption + remembering "should Alfred be running?"
object Reliability {

    // Is Android allowed to freeze/kill Alfred to save battery? false = it can.
    fun isBatteryExempt(ctx: Context): Boolean {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    // Shows Android's popup: "Let Alfred always run in background?" -> user taps Allow.
    fun requestBatteryExemption(ctx: Context) {
        if (isBatteryExempt(ctx)) return
        try {
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        } catch (e: Exception) {
            // Fallback: open the general battery optimization list
            val i = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        }
    }

    // "wanted" = the user turned Alfred ON and has not turned it OFF.
    // After a reboot we use this to decide whether to show the "Tap to start Alfred" notification.
    fun setWanted(ctx: Context, wanted: Boolean) {
        ctx.getSharedPreferences("luna", Context.MODE_PRIVATE)
            .edit().putBoolean("wanted", wanted).apply()
    }

    fun isWanted(ctx: Context): Boolean =
        ctx.getSharedPreferences("luna", Context.MODE_PRIVATE).getBoolean("wanted", false)
}
