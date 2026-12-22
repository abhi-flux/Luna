package com.abhi.luna

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

// Phase 7: things Luna finds out or writes down for you.
// Luna never talks, so answers (weather, questions) appear as a notification.
object InfoActions {

    // ---------- showing an answer ----------

    private var nextId = 2000

    fun show(ctx: Context, title: String, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("luna_answers", "Luna answers", NotificationManager.IMPORTANCE_HIGH)
        )
        val n = Notification.Builder(ctx, "luna_answers")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        nm.notify(nextId++, n)
        ctx.getSharedPreferences("luna", Context.MODE_PRIVATE).edit()
            .putString("last_answer", "$title: $text").apply()
    }

    // ---------- calendar events and reminders ----------

    // date = "yyyy-MM-dd" (empty = today/tomorrow), time = "HH:mm" (empty = 09:00)
    fun addEvent(
        ctx: Context, title: String, date: String, time: String,
        durationMin: Int, alertMinutesBefore: Int, kind: String
    ): String {
        if (title.isBlank()) throw IllegalArgumentException("no title")
        Executor.needPermission(ctx, Manifest.permission.READ_CALENDAR, "calendar")
        Executor.needPermission(ctx, Manifest.permission.WRITE_CALENDAR, "calendar")

        val start = parseStart(date, time)
        val end = start + maxOf(5, durationMin) * 60_000L

        val v = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId(ctx))
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DTSTART, start)
            put(CalendarContract.Events.DTEND, end)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
        }
        val uri = ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v)
            ?: throw IllegalStateException("calendar refused the event")
        val eventId = ContentUris.parseId(uri)

        val r = ContentValues().apply {
            put(CalendarContract.Reminders.EVENT_ID, eventId)
            put(CalendarContract.Reminders.MINUTES, alertMinutesBefore)
            put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
        }
        ctx.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, r)

        val shown = SimpleDateFormat("EEE d MMM, HH:mm", Locale.ENGLISH).format(start)
        return "$kind added: $title ($shown)"
    }

    private fun parseStart(date: String, time: String): Long {
        val cal = Calendar.getInstance()
        val now = cal.timeInMillis
        var h = 9
        var m = 0
        if (time.isNotBlank()) {
            try {
                val parts = time.trim().split(":")
                h = parts[0].trim().toInt()
                m = parts.getOrNull(1)?.trim()?.take(2)?.toInt() ?: 0
            } catch (e: Exception) {
                throw IllegalArgumentException("time unclear ('$time')")
            }
        }
        if (date.isNotBlank()) {
            val d = try {
                SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date.trim())
            } catch (e: Exception) {
                null
            } ?: throw IllegalArgumentException("date unclear ('$date')")
            cal.time = d
        }
        cal.set(Calendar.HOUR_OF_DAY, h)
        cal.set(Calendar.MINUTE, m)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        // No date given and that time already passed today -> tomorrow.
        if (date.isBlank() && cal.timeInMillis <= now) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    private fun calendarId(ctx: Context): Long {
        val c = ctx.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID),
            "${CalendarContract.Calendars.VISIBLE}=1 AND " +
                "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL}>=${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}",
            null,
            "${CalendarContract.Calendars.IS_PRIMARY} DESC"
        )
        c?.use { if (it.moveToFirst()) return it.getLong(0) }
        throw IllegalStateException("no writable calendar found (sign in to a Google account on this phone)")
    }

    // ---------- weather (Open-Meteo: free, no key) ----------

    fun weather(ctx: Context, cityFromVoice: String): String {
        val prefs = ctx.getSharedPreferences("luna", Context.MODE_PRIVATE)
        val city = cityFromVoice.ifBlank { prefs.getString("home_city", "") ?: "" }.trim()
        if (city.isEmpty()) {
            throw IllegalStateException("which city? Say it, or save a home city in the Luna app")
        }

        val geo = JSONObject(
            httpGet("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + enc(city))
        )
        val place = geo.optJSONArray("results")?.optJSONObject(0)
            ?: throw IllegalStateException("couldn't find a city called '$city'")
        val lat = place.getDouble("latitude")
        val lon = place.getDouble("longitude")
        val name = place.optString("name", city)

        val w = JSONObject(
            httpGet(
                "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                    "&current=temperature_2m,apparent_temperature,weather_code,relative_humidity_2m,wind_speed_10m" +
                    "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                    "&timezone=auto&forecast_days=1"
            )
        )
        val cur = w.getJSONObject("current")
        val daily = w.getJSONObject("daily")
        val line = "%s: %.0f°C (feels %.0f°C), %s. Today %.0f–%.0f°C, rain chance %d%%, humidity %d%%, wind %.0f km/h.".format(
            name,
            cur.getDouble("temperature_2m"),
            cur.getDouble("apparent_temperature"),
            weatherText(cur.getInt("weather_code")),
            daily.getJSONArray("temperature_2m_min").getDouble(0),
            daily.getJSONArray("temperature_2m_max").getDouble(0),
            daily.getJSONArray("precipitation_probability_max").optInt(0),
            cur.getInt("relative_humidity_2m"),
            cur.getDouble("wind_speed_10m")
        )
        show(ctx, "Weather", line)
        return line
    }

    private fun weatherText(code: Int) = when (code) {
        0 -> "clear sky"
        1 -> "mostly clear"
        2 -> "partly cloudy"
        3 -> "overcast"
        45, 48 -> "fog"
        in 51..57 -> "drizzle"
        in 61..67 -> "rain"
        in 71..77 -> "snow"
        in 80..82 -> "rain showers"
        85, 86 -> "snow showers"
        95 -> "thunderstorm"
        96, 99 -> "thunderstorm with hail"
        else -> "unsettled"
    }

    // ---------- answering questions ----------

    // First tries DuckDuckGo's instant answers (real web facts), then the AI itself.
    fun answer(ctx: Context, question: String): String {
        if (question.isBlank()) throw IllegalArgumentException("no question")
        var text = ""
        try {
            val j = JSONObject(
                httpGet(
                    "https://api.duckduckgo.com/?format=json&no_html=1&skip_disambig=1&q=" + enc(question)
                )
            )
            text = j.optString("Answer", "").ifBlank { j.optString("AbstractText", "") }
        } catch (e: Exception) {
            // fall through to the AI
        }
        if (text.isBlank()) {
            text = Brain.askPlain(
                ctx,
                "Answer in at most 3 short sentences. If the question needs live data you do not " +
                    "have (news, scores, prices), say so briefly.\n\nQuestion: $question"
            )
        }
        show(ctx, question.take(60), text)
        return "answered: ${text.take(80)}"
    }

    // ---------- tiny web helper ----------

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun httpGet(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 12000
            c.setRequestProperty("User-Agent", "Luna/1.0")
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException("HTTP $code")
            return body
        } finally {
            c.disconnect()
        }
    }
}
