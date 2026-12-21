package com.abhi.luna

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

// An accessibility service is a helper that Android lets tap buttons for you.
// You switch it on once in Settings. Alfred uses it for two things:
//   1. Opening apps from the background (Android 15 blocks normal apps from doing that)
//   2. Tapping buttons on screen, for example "Send" in WhatsApp
// Alfred does not read, save or send what is on your screen.
class LunaAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Not needed. We only act when Alfred asks us to.
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    // Looks for a button whose label is exactly `label` and taps it.
    // Keeps trying until `timeoutMs`, because the app may still be opening.
    fun clickByDescription(label: String, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val root = rootInActiveWindow
            if (root != null) {
                val nodes = root.findAccessibilityNodeInfosByText(label)
                for (n in nodes) {
                    val exact = n.contentDescription?.toString()?.equals(label, ignoreCase = true) == true
                    if (!exact) continue
                    var node: AccessibilityNodeInfo? = n
                    while (node != null && !node.isClickable) node = node.parent
                    if (node != null && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                }
            }
            try {
                Thread.sleep(400)
            } catch (e: InterruptedException) {
                return false
            }
        }
        return false
    }

    companion object {
        @Volatile var instance: LunaAccessibilityService? = null
    }
}
