package com.abhi.luna

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings

// Phase 7: things that change the phone itself.
// Wi-Fi / Bluetooth / hotspot: Android does not let apps flip these directly any more,
// so Luna opens the quick settings panel and taps the tile, like a finger would.
object SystemActions {

    private fun service(): LunaAccessibilityService =
        LunaAccessibilityService.instance
            ?: throw IllegalStateException("turn on Luna accessibility first (needed for this)")

    // wifi / bluetooth / hotspot
    fun toggle(what: String, state: String): String {
        val want: Boolean? = when (state) {
            "on" -> true
            "off" -> false
            else -> null
        }
        val (labels, nice) = when (what) {
            "wifi" -> listOf("wi-fi", "wifi", "internet") to "Wi-Fi"
            "bluetooth" -> listOf("bluetooth") to "Bluetooth"
            "hotspot" -> listOf("hotspot", "tethering") to "Hotspot"
            else -> throw IllegalArgumentException("unknown setting '$what'")
        }
        return service().toggleSetting(labels, nice, want)
    }

    // Screen brightness. Needs the one-time "Modify system settings" permission.
    fun brightness(ctx: Context, change: String, level: Int): String {
        if (!Settings.System.canWrite(ctx)) {
            Executor.launch(
                ctx,
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${ctx.packageName}"))
            )
            throw SecurityException("allow 'Modify system settings' for Luna, then ask again")
        }
        val cr = ctx.contentResolver
        val current = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128)
        val target = when {
            level in 0..100 -> level * 255 / 100
            change == "up" -> current + 64
            change == "down" -> current - 64
            change == "max" -> 255
            change == "min" -> 10
            else -> throw IllegalArgumentException("brightness request unclear")
        }.coerceIn(1, 255)
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, target)
        return "brightness ${target * 100 / 255}%"
    }

    // screenshot / lock / home / back / recents / notifications
    fun system(command: String): String {
        val s = service()
        val action = when (command) {
            "screenshot" -> AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
            "lock" -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            else -> throw IllegalArgumentException("unknown system command '$command'")
        }
        if (!s.global(action)) throw IllegalStateException("Android refused '$command'")
        return command
    }

    // camera: "open" just opens it, "photo" opens it and presses the shutter button.
    fun camera(ctx: Context, mode: String): String {
        Executor.launch(ctx, Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
        if (mode != "photo") return "camera opened"
        val s = service()
        try {
            Thread.sleep(1800) // let the camera app start
        } catch (e: InterruptedException) {
            // ignore
        }
        val ok = s.clickAnyLabel(listOf("shutter", "take photo", "take picture", "capture"), 6000)
        return if (ok) "photo taken" else "camera opened, but couldn't find the shutter button"
    }
}
