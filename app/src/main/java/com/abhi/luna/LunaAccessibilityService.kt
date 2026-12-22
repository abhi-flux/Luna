package com.abhi.luna

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

// An accessibility service is a helper that Android lets tap buttons for you.
// You switch it on once in Settings. Luna uses it for two things:
//   1. Opening apps from the background (Android 15 blocks normal apps from doing that)
//   2. Tapping buttons on screen, for example "Send" in WhatsApp
// Luna does not read, save or send what is on your screen.
class LunaAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Not needed. We only act when Luna asks us to.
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

    // ---------- Phase 7: system buttons (home, back, lock, screenshot...) ----------

    fun global(action: Int): Boolean = performGlobalAction(action)

    private fun sleepMs(ms: Long) {
        try { Thread.sleep(ms) } catch (e: InterruptedException) { /* ignore */ }
    }

    // Every window we can see (the app, and also the quick settings panel).
    private fun roots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { list.add(it) }
        try {
            windows?.forEach { w -> w.root?.let { list.add(it) } }
        } catch (e: Exception) {
            // ignore
        }
        return list
    }

    private fun collect(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>) {
        if (node == null) return
        out.add(node)
        for (i in 0 until node.childCount) collect(node.getChild(i), out)
    }

    private fun labelOf(n: AccessibilityNodeInfo): String =
        listOfNotNull(n.text?.toString(), n.contentDescription?.toString()).joinToString(" ").lowercase()

    private fun clickableAncestor(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var x: AccessibilityNodeInfo? = n
        while (x != null && !x.isClickable) x = x.parent
        return x
    }

    // Finds a quick-settings tile (a button that can be ON or OFF) by its name.
    private fun findTile(labels: List<String>, timeoutMs: Long): AccessibilityNodeInfo? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            for (r in roots()) {
                val all = mutableListOf<AccessibilityNodeInfo>()
                collect(r, all)
                for (n in all) {
                    val l = labelOf(n)
                    if (l.isEmpty() || labels.none { l.contains(it) }) continue
                    val c = clickableAncestor(n) ?: continue
                    if (c.isCheckable) return c // real tiles can be switched on/off
                }
            }
            sleepMs(300)
        }
        return null
    }

    // Some phones show a small panel with a switch after you tap the tile.
    private fun findSwitch(labels: List<String>): AccessibilityNodeInfo? {
        for (r in roots()) {
            val all = mutableListOf<AccessibilityNodeInfo>()
            collect(r, all)
            for (n in all) {
                val cls = n.className?.toString() ?: ""
                if (!cls.contains("Switch") && !cls.contains("Toggle")) continue
                var x: AccessibilityNodeInfo? = n
                var depth = 0
                while (x != null && depth < 4) {
                    val l = labelOf(x)
                    if (labels.any { l.contains(it) }) return n
                    x = x.parent
                    depth++
                }
            }
        }
        return null
    }

    // Opens quick settings, flips the named tile ON or OFF, and closes the panel again.
    // wantOn: true = on, false = off, null = just toggle.
    fun toggleSetting(labels: List<String>, nice: String, wantOn: Boolean?): String {
        performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
        sleepMs(1100)
        val tile = findTile(labels, 5000)
        if (tile == null) {
            closePanel(labels)
            return "couldn't find the $nice tile in quick settings"
        }
        val wasOn = tile.isChecked
        val result: String
        if (wantOn != null && wasOn == wantOn) {
            result = "$nice already ${if (wantOn) "on" else "off"}"
        } else {
            tile.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            sleepMs(1000)
            // If a small panel with a switch popped up, use that switch instead.
            val sw = findSwitch(labels)
            if (sw != null && wantOn != null && sw.isChecked != wantOn) {
                clickableAncestor(sw)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    ?: sw.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                sleepMs(600)
            }
            result = "$nice ${if (wantOn == true) "turned on" else if (wantOn == false) "turned off" else "toggled"}"
        }
        closePanel(labels)
        return result
    }

    private fun closePanel(labels: List<String>) {
        performGlobalAction(GLOBAL_ACTION_BACK)
        sleepMs(500)
        // If the panel is still open, close it once more. (Never press Back twice blindly:
        // the second press would go "back" inside whatever app is open.)
        if (findTile(labels, 700) != null) performGlobalAction(GLOBAL_ACTION_BACK)
    }

    // Taps the first button whose text or description CONTAINS one of `labels`.
    fun clickAnyLabel(labels: List<String>, timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            for (r in roots()) {
                val all = mutableListOf<AccessibilityNodeInfo>()
                collect(r, all)
                for (n in all) {
                    val l = labelOf(n)
                    if (l.isEmpty() || labels.none { l.contains(it) }) continue
                    val c = clickableAncestor(n) ?: continue
                    if (c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                }
            }
            sleepMs(400)
        }
        return false
    }

    companion object {
        @Volatile var instance: LunaAccessibilityService? = null
    }
}
