package com.abhi.luna

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Luna's "brain": sends the words you said to freellmapi (running in Termux on this
// same phone) and gets back ONE action, for example: {"action":"torch","params":{"state":"on"}}
object Brain {

    data class Action(
        val action: String,
        val params: JSONObject,
        val raw: String,
        val millis: Long
    )

    // Reads your saved settings (key, address, model) and asks the brain.
    fun askWithPrefs(context: Context, command: String): Action {
        val p = context.getSharedPreferences("luna", Context.MODE_PRIVATE)
        val key = p.getString("api_key", "") ?: ""
        val url = p.getString("base_url", "http://127.0.0.1:3001") ?: "http://127.0.0.1:3001"
        val model = p.getString("model", "auto") ?: "auto"
        if (key.isBlank()) {
            throw IllegalStateException("API key not set. Open the Luna app and save it.")
        }
        return ask(url, key, model, command)
    }

    // A normal question -> a normal text answer (not an action). Used for "Luna, what is...".
    fun askPlain(context: Context, prompt: String): String {
        val p = context.getSharedPreferences("luna", Context.MODE_PRIVATE)
        val key = p.getString("api_key", "") ?: ""
        val url = p.getString("base_url", "http://127.0.0.1:3001") ?: "http://127.0.0.1:3001"
        val model = p.getString("model", "auto") ?: "auto"
        if (key.isBlank()) throw IllegalStateException("API key not set. Open the Luna app and save it.")
        val body = JSONObject().apply {
            put("model", model)
            put("temperature", 0.3)
            put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        }
        val conn = URL(url.trimEnd('/') + "/v1/chat/completions").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 5000
            conn.readTimeout = 40000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException("HTTP $code: ${text.take(200)}")
            return JSONObject(text).getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content", "").trim()
                .ifBlank { throw IOException("The AI sent an empty answer.") }
        } finally {
            conn.disconnect()
        }
    }

    // The free AI sometimes stalls or is busy. Instead of waiting 40 seconds once,
    // wait 20 seconds up to 3 times; the next try often lands on a faster model.
    fun ask(baseUrl: String, apiKey: String, model: String, command: String): Action {
        val started = System.currentTimeMillis()
        var last: Exception? = null
        for (attempt in 1..3) {
            try {
                return askOnce(baseUrl, apiKey, model, command, 20000).copy(
                    millis = System.currentTimeMillis() - started
                )
            } catch (e: java.net.SocketTimeoutException) {
                last = e
            } catch (e: IOException) {
                val m = e.message ?: ""
                // Only retry for "busy / server problem / empty answer". Wrong key etc. stops at once.
                val retryable = m.startsWith("HTTP 5") || m.startsWith("HTTP 429") || m.contains("empty answer")
                if (!retryable) throw e
                last = e
            }
            try {
                Thread.sleep(400)
            } catch (ie: InterruptedException) {
                break
            }
        }
        throw IOException("The AI is too slow or busy right now (tried 3 times). Say it again in a moment. (${last?.message})")
    }

    private fun askOnce(
        baseUrl: String, apiKey: String, model: String, command: String, readTimeoutMs: Int
    ): Action {
        val started = System.currentTimeMillis()

        val body = JSONObject().apply {
            put("model", model)
            put("temperature", 0)
            put("max_tokens", 600)
            put(
                "messages", JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemPrompt()))
                    .put(JSONObject().put("role", "user").put("content", command))
            )
        }

        val conn = URL(baseUrl.trimEnd('/') + "/v1/chat/completions").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 5000
            conn.readTimeout = readTimeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $apiKey")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw IOException("HTTP $code: ${text.take(200)}")
            }

            val content = JSONObject(text)
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .optString("content", "")
            if (content.isBlank()) {
                throw IOException("The AI sent an empty answer. Try another model.")
            }

            val parsed = extractJson(content)
            val steps = parsed.optJSONArray("actions")
            if (steps != null && steps.length() > 0) {
                // The user asked for several things in one sentence.
                return Action(
                    action = "multi",
                    params = JSONObject().put("steps", steps),
                    raw = content,
                    millis = System.currentTimeMillis() - started
                )
            }
            return Action(
                action = parsed.optString("action", "unknown"),
                params = parsed.optJSONObject("params") ?: JSONObject(),
                raw = content,
                millis = System.currentTimeMillis() - started
            )
        } finally {
            conn.disconnect()
        }
    }

    // AIs sometimes wrap the JSON in extra words or ``` marks. Grab just the { ... } part.
    private fun extractJson(content: String): JSONObject {
        val start = content.indexOf('{')
        val end = content.lastIndexOf('}')
        if (start < 0 || end <= start) {
            throw IOException("No JSON in answer: ${content.take(120)}")
        }
        return JSONObject(content.substring(start, end + 1))
    }

    private fun systemPrompt(): String {
        val now = SimpleDateFormat("EEEE, yyyy-MM-dd HH:mm", Locale.ENGLISH).format(Date())
        return """
You are the command parser inside Luna, a voice assistant on an Android phone.
The user's words come from speech recognition and often contain mistakes: the user speaks Indian English (sometimes mixing Hindi words), and the recognizer mishears words, numbers, names and app names (for example "a m" for "AM", "to" for "two", "tore" for "torch", "you tube" for "YouTube", "what's up" for "WhatsApp", "kaul" for "call").
The input is either one sentence, or a numbered list of alternatives from the recognizer (best guess first). Use ALL the alternatives together to decide what the user most likely said, then act on that. Prefer the command that fits one of the actions below over a literal reading.
Keep message text as the user most likely said it, but fix obvious recognition errors.

Reply with ONE JSON object only. No explanation, no markdown, no extra text.
Format for ONE task: {"action": "<name>", "params": { ... }}
If the user asks for SEVERAL things in one sentence (for example "open ChatGPT and then call my dad"), reply with all of them, in the order spoken, like this:
{"actions": [{"action": "<name>", "params": { ... }}, {"action": "<name>", "params": { ... }}]}
Use at most 5 actions.
Example: "open youtube and then call mom" ->
{"actions": [{"action": "open_app", "params": {"app": "YouTube"}}, {"action": "call", "params": {"contact": "mom"}}]}

Actions and their params:
- open_app: {"app": "<app name>"}
- torch: {"state": "on" | "off" | "toggle"}
- volume: {"change": "up" | "down" | "mute" | "unmute" | "set", "level": <0-100, only for set>}
- brightness: {"change": "up" | "down" | "max" | "min"} or {"level": <0-100>}
- wifi: {"state": "on" | "off" | "toggle"}
- bluetooth: {"state": "on" | "off" | "toggle"}
- hotspot: {"state": "on" | "off" | "toggle"}
- set_alarm: {"hour": <0-23>, "minute": <0-59>, "label": "<optional>"}
- set_timer: {"seconds": <number>, "label": "<optional>"}
- add_event: {"title": "<text>", "date": "YYYY-MM-DD", "time": "HH:mm", "duration_minutes": <number, default 60>}
- reminder: {"text": "<what to be reminded about>", "date": "YYYY-MM-DD", "time": "HH:mm"}
- call: {"contact": "<name or number>"}
- send_sms: {"contact": "<name or number>", "message": "<text>"}
- send_whatsapp: {"contact": "<name or number>", "message": "<text>"}
- music: {"command": "play" | "pause" | "next" | "previous"}
- weather: {"city": "<city, or empty for the user's home city>"}
- answer: {"question": "<the question to look up or answer, as a full sentence>"}
- search: {"query": "<what to search for>", "where": "google" | "youtube" | "maps"}   (default "google")
- camera: {"mode": "open" | "photo"}
- system: {"command": "screenshot" | "lock" | "home" | "back" | "recents" | "notifications"}
- unknown: {"reason": "<short reason>"}

Rules:
- If an alarm has no AM or PM, pick the next upcoming time using the current time.
- For add_event and reminder, turn words like "tomorrow", "next Monday", "at 5" into a real date (YYYY-MM-DD) and 24-hour time using the current date and time below. If no date is said, leave "date" empty.
- Use "search" when the user says search, google, look up, find online, or search on YouTube / Maps: it opens the results on screen. Use "answer" instead when the user just asks a question and wants a short reply.
- Use "answer" for general questions (who, what, why, how, tell me about...). Use "weather" for weather questions.
- If you are not sure what the user wants, use the unknown action.

Current local time: $now
""".trimIndent()
    }
}
