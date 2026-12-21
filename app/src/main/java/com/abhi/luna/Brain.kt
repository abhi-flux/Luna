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

// Alfred's "brain": sends the words you said to freellmapi (running in Termux on this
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
            throw IllegalStateException("API key not set. Open the Alfred app and save it.")
        }
        return ask(url, key, model, command)
    }

    fun ask(baseUrl: String, apiKey: String, model: String, command: String): Action {
        val started = System.currentTimeMillis()

        val body = JSONObject().apply {
            put("model", model)
            put("temperature", 0)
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
            conn.readTimeout = 40000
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
        val now = SimpleDateFormat("EEEE HH:mm", Locale.ENGLISH).format(Date())
        return """
You are the command parser inside Alfred, a voice assistant on an Android phone.
The user's words come from speech recognition and often contain mistakes: the user speaks Indian English (sometimes mixing Hindi words), and the recognizer mishears words, numbers, names and app names (for example "a m" for "AM", "to" for "two", "tore" for "torch", "you tube" for "YouTube", "what's up" for "WhatsApp", "kaul" for "call").
The input is either one sentence, or a numbered list of alternatives from the recognizer (best guess first). Use ALL the alternatives together to decide what the user most likely said, then act on that. Prefer the command that fits one of the actions below over a literal reading.
Keep message text as the user most likely said it, but fix obvious recognition errors.

Reply with ONE JSON object only. No explanation, no markdown, no extra text.
Format: {"action": "<name>", "params": { ... }}

Actions and their params:
- open_app: {"app": "<app name>"}
- torch: {"state": "on" | "off" | "toggle"}
- volume: {"change": "up" | "down" | "mute" | "unmute" | "set", "level": <0-100, only for set>}
- wifi: {"state": "on" | "off"}
- bluetooth: {"state": "on" | "off"}
- set_alarm: {"hour": <0-23>, "minute": <0-59>, "label": "<optional>"}
- set_timer: {"seconds": <number>, "label": "<optional>"}
- call: {"contact": "<name or number>"}
- send_sms: {"contact": "<name or number>", "message": "<text>"}
- send_whatsapp: {"contact": "<name or number>", "message": "<text>"}
- music: {"command": "play" | "pause" | "next" | "previous"}
- unknown: {"reason": "<short reason>"}

Rules:
- If an alarm has no AM or PM, pick the next upcoming time using the current time.
- If you are not sure what the user wants, use the unknown action.

Current local time: $now
""".trimIndent()
    }
}
