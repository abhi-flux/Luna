package com.abhi.luna

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

// Luna's "hands": takes the action the brain chose and really does it.
// Every function returns a short sentence about what happened (shown in the notification),
// or throws an error with the reason (shown too, with a long buzz).
object Executor {

    // Phone numbers saved without a country code get this one (91 = India).
    private const val DEFAULT_COUNTRY_CODE = "91"

    @Volatile private var torchOn = false

    fun run(ctx: Context, a: Brain.Action): String {
        val p = a.params
        return when (a.action) {
            "multi" -> multi(ctx, p.optJSONArray("steps"))
            "search" -> search(ctx, p.optString("query", ""), p.optString("where", "google"))
            "torch" -> torch(ctx, p.optString("state", "toggle"))
            "volume" -> volume(ctx, p.optString("change", ""), p.optInt("level", -1))
            "open_app" -> openApp(ctx, p.optString("app", ""))
            "set_alarm" -> setAlarm(ctx, p.optInt("hour", -1), p.optInt("minute", 0), p.optString("label", ""))
            "set_timer" -> setTimer(ctx, p.optInt("seconds", -1), p.optString("label", ""))
            "call" -> call(ctx, p.optString("contact", ""))
            "send_sms" -> sendSms(ctx, p.optString("contact", ""), p.optString("message", ""))
            "send_whatsapp" -> sendWhatsapp(ctx, p.optString("contact", ""), p.optString("message", ""))
            "music" -> music(ctx, p.optString("command", ""))
            "wifi", "bluetooth", "hotspot" -> SystemActions.toggle(a.action, p.optString("state", "toggle"))
            "brightness" -> SystemActions.brightness(ctx, p.optString("change", ""), p.optInt("level", -1))
            "system" -> SystemActions.system(p.optString("command", ""))
            "camera" -> SystemActions.camera(ctx, p.optString("mode", "open"))
            "add_event" -> InfoActions.addEvent(
                ctx, p.optString("title", ""), p.optString("date", ""), p.optString("time", ""),
                p.optInt("duration_minutes", 60), 10, "event"
            )
            "reminder" -> InfoActions.addEvent(
                ctx, p.optString("text", ""), p.optString("date", ""), p.optString("time", ""),
                15, 0, "reminder"
            )
            "weather" -> InfoActions.weather(ctx, p.optString("city", ""))
            "answer" -> InfoActions.answer(ctx, p.optString("question", ""))
            else ->
                throw UnsupportedOperationException("didn't understand (${p.optString("reason", a.action)})")
        }
    }

    // ---------- search (opens the results on screen) ----------

    private fun search(ctx: Context, query: String, where: String): String {
        if (query.isBlank()) throw IllegalArgumentException("nothing to search for")
        val q = Uri.encode(query)
        val (intent, name) = when (where.lowercase()) {
            "youtube" -> Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$q")) to "YouTube"
            "maps" -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")) to "Maps"
            else -> Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$q")) to "Google"
        }
        launch(ctx, intent)
        return "searching $name for '$query'"
    }

    // ---------- several actions in one sentence ----------

    // Runs the steps one after another. Waits a little between them so, for example,
    // an app has time to open before the next step starts.
    private fun multi(ctx: Context, steps: JSONArray?): String {
        if (steps == null || steps.length() == 0) throw IllegalArgumentException("no steps")
        val done = mutableListOf<String>()
        val count = minOf(steps.length(), 5)
        for (i in 0 until count) {
            val st = steps.getJSONObject(i)
            val act = Brain.Action(
                st.optString("action", "unknown"), st.optJSONObject("params") ?: JSONObject(), "", 0
            )
            try {
                done.add(run(ctx, act))
            } catch (e: Exception) {
                throw IllegalStateException(
                    "step ${i + 1} (${act.action}) failed: ${e.message}" +
                        if (done.isNotEmpty()) " | done: ${done.joinToString("; ")}" else ""
                )
            }
            if (i < count - 1) {
                try {
                    Thread.sleep(if (act.action == "open_app" || act.action == "camera") 2500L else 1200L)
                } catch (ie: InterruptedException) {
                    break
                }
            }
        }
        return done.joinToString("  >  ")
    }

    // ---------- torch ----------

    private fun torch(ctx: Context, state: String): String {
        val cm = ctx.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: throw IllegalStateException("no flashlight found")
        val on = when (state) {
            "on" -> true
            "off" -> false
            else -> !torchOn
        }
        cm.setTorchMode(id, on)
        torchOn = on
        return "torch ${if (on) "on" else "off"}"
    }

    // ---------- volume (media volume) ----------

    private fun volume(ctx: Context, change: String, level: Int): String {
        val am = ctx.getSystemService(AudioManager::class.java)
        val show = AudioManager.FLAG_SHOW_UI
        val stream = AudioManager.STREAM_MUSIC
        when (change) {
            "up" -> repeat(2) { am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, show) }
            "down" -> repeat(2) { am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, show) }
            "mute" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, show)
            "unmute" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, show)
            "set" -> {
                if (level !in 0..100) throw IllegalArgumentException("volume level missing")
                val max = am.getStreamMaxVolume(stream)
                val target = (level * max / 100.0).roundToInt().coerceIn(0, max)
                am.setStreamVolume(stream, target, show)
            }
            else -> throw IllegalArgumentException("unknown volume change '$change'")
        }
        return "volume $change" + if (change == "set") " $level%" else ""
    }

    // ---------- open an app ----------

    private fun openApp(ctx: Context, name: String): String {
        if (name.isBlank()) throw IllegalArgumentException("no app name")
        val pm = ctx.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)

        // "you tube" and "YouTube" should match, so ignore spaces and capital letters.
        fun norm(s: String) = s.lowercase().replace(" ", "")
        val wanted = norm(name)

        val labelled = apps.map { it to norm(it.loadLabel(pm).toString()) }
        val match = labelled.filter { it.second.contains(wanted) }.minByOrNull { it.second.length }
            ?: labelled.filter { it.second.isNotEmpty() && wanted.contains(it.second) }
                .maxByOrNull { it.second.length }
            ?: throw IllegalStateException("no app called '$name'")

        val pkg = match.first.activityInfo.packageName
        val intent = pm.getLaunchIntentForPackage(pkg)
            ?: throw IllegalStateException("can't open '$name'")
        launch(ctx, intent)
        return "opened ${match.first.loadLabel(pm)}"
    }

    // ---------- alarm and timer (uses your Clock app) ----------

    private fun setAlarm(ctx: Context, hour: Int, minute: Int, label: String): String {
        if (hour !in 0..23 || minute !in 0..59) throw IllegalArgumentException("alarm time unclear")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotBlank()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        launch(ctx, intent)
        return "alarm set for %02d:%02d".format(hour, minute)
    }

    private fun setTimer(ctx: Context, seconds: Int, label: String): String {
        if (seconds <= 0) throw IllegalArgumentException("timer length unclear")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotBlank()) intent.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        launch(ctx, intent)
        return "timer set for $seconds seconds"
    }

    // ---------- call ----------

    @SuppressLint("MissingPermission")
    private fun call(ctx: Context, contact: String): String {
        needPermission(ctx, Manifest.permission.CALL_PHONE, "phone (call)")
        val number = resolveNumber(ctx, contact)
        val tm = ctx.getSystemService(TelecomManager::class.java)
        tm.placeCall(Uri.fromParts("tel", number, null), Bundle())
        return "calling $contact"
    }

    // ---------- SMS ----------

    private fun sendSms(ctx: Context, contact: String, message: String): String {
        if (message.isBlank()) throw IllegalArgumentException("no message text")
        needPermission(ctx, Manifest.permission.SEND_SMS, "SMS")
        val number = resolveNumber(ctx, contact)
        val sms = ctx.getSystemService(SmsManager::class.java)
        val parts = sms.divideMessage(message)
        sms.sendMultipartTextMessage(number, null, parts, null, null)
        return "SMS sent to $contact"
    }

    // ---------- WhatsApp ----------

    private fun sendWhatsapp(ctx: Context, contact: String, message: String): String {
        if (message.isBlank()) throw IllegalArgumentException("no message text")
        val number = whatsappNumber(resolveNumber(ctx, contact))
        val uri = Uri.parse("https://wa.me/$number?text=${Uri.encode(message)}")
        launch(ctx, Intent(Intent.ACTION_VIEW, uri).setPackage("com.whatsapp"))

        // The chat opens with your text filled in. The accessibility service taps "Send".
        val service = LunaAccessibilityService.instance
            ?: return "WhatsApp opened for $contact, tap Send (turn on Luna accessibility to auto-send)"
        return if (service.clickByDescription("Send", 9000)) {
            "WhatsApp sent to $contact"
        } else {
            "WhatsApp opened for $contact, but couldn't tap Send"
        }
    }

    // ---------- music (same as pressing the media buttons) ----------

    private fun music(ctx: Context, command: String): String {
        val code = when (command) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> throw IllegalArgumentException("unknown music command '$command'")
        }
        val am = ctx.getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return "music $command"
    }

    // ---------- helpers ----------

    // Android blocks background apps from opening screens.
    // Going through the accessibility service is allowed, so we use it when it's on.
    internal fun launch(ctx: Context, intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val service = LunaAccessibilityService.instance
        if (service != null) service.startActivity(intent) else ctx.startActivity(intent)
    }

    internal fun needPermission(ctx: Context, permission: String, what: String) {
        if (ctx.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("$what permission not allowed. Allow it in the Luna app settings.")
        }
    }

    // A name like "Rahul" -> his phone number from your contacts.
    private fun resolveNumber(ctx: Context, contact: String): String {
        if (contact.isBlank()) throw IllegalArgumentException("no contact name")
        if (contact.count { it.isDigit() } >= 5) return contact.filter { it.isDigit() || it == '+' }

        needPermission(ctx, Manifest.permission.READ_CONTACTS, "contacts")
        val cursor = ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$contact%"),
            "LENGTH(${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME}) ASC" // closest name first
        )
        cursor?.use {
            if (it.moveToFirst()) return it.getString(0)
        }
        throw IllegalStateException("no contact called '$contact'")
    }

    // WhatsApp links need the number with country code and no symbols.
    private fun whatsappNumber(raw: String): String {
        val digits = raw.filter { it.isDigit() }
        return when {
            raw.trim().startsWith("+") -> digits
            digits.length == 10 -> DEFAULT_COUNTRY_CODE + digits
            digits.length == 11 && digits.startsWith("0") -> DEFAULT_COUNTRY_CODE + digits.drop(1)
            else -> digits
        }
    }
}
