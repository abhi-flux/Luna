package com.abhi.luna

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

// Luna's always-on background worker (a "foreground service").
//
// Two stages, one after the other:
//   1. WAKE    - listen only for the word "luna" (tiny vocabulary, cheap).
//   2. COMMAND - after the buzz, listen for ONE command with the full English
//                vocabulary (up to 10 seconds), turn it into text, then go back to WAKE.
class LunaService : Service() {

    private enum class Mode { IDLE, WAKE, COMMAND, CONFIRM }

    @Volatile private var mode = Mode.IDLE
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var speechService: SpeechService? = null
    private var started = false
    private var lastCommand = ""
    @Volatile private var lastWakeAt = 0L
    private var wakeLock: PowerManager.WakeLock? = null

    // Google speech recognizer (used for commands). It must be used on the main thread.
    private val main = Handler(Looper.getMainLooper())
    private var googleRec: SpeechRecognizer? = null
    private val googleTimeout = Runnable {
        destroyGoogle()
        if (mode == Mode.COMMAND) {
            mode = Mode.IDLE
            worker.execute { startWake() }
        }
    }

    // All microphone switching happens on this one background thread, one job at a time.
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()

    // Asking the brain takes a few seconds, so it gets its own thread.
    private val brainExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val first = buildNotification("Starting...")
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, first)
            }
        } catch (e: Exception) {
            // Android 14/15 refuses to start a microphone service from the background
            // (for example when the system tries to restart us). Don't crash: stop quietly.
            // Opening the app (or tapping the "Luna is asleep" notification) starts her again.
            Log.e("Luna", "Cannot start in background: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_TALK && mode == Mode.WAKE) {
            // "Talk now" button: skip the wake word and listen for a command right away.
            lastWakeAt = System.currentTimeMillis()
            mode = Mode.IDLE
            worker.execute { startCommand() }
        }

        if (!started) {
            started = true
            // Keep the CPU awake so listening continues with the screen off.
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "luna:listen").apply { acquire() }
            lastCommand = getSharedPreferences("luna", MODE_PRIVATE).getString("last_command", "") ?: ""
            worker.execute { loadModelThenWake() }
        }
        return START_STICKY // if Android kills us, ask it to restart us
    }

    // ---------------- loading ----------------

    private fun loadModelThenWake() {
        try {
            updateNotification("Loading speech model... (first start takes a while)")
            val modelDir = prepareModel()
            model = Model(modelDir.absolutePath)
            startWake()
        } catch (e: Exception) {
            updateNotification("Error: ${e.message}")
        }
    }

    // The model lives inside the APK. Vosk needs normal files,
    // so on the first start we copy it into the app's private storage.
    private fun prepareModel(): File {
        val target = File(filesDir, "vosk-model")
        val doneMarker = File(target, ".copied")
        if (!doneMarker.exists()) {
            target.deleteRecursively()
            copyAssetDir("model", target)
            doneMarker.writeText("ok")
        }
        return target
    }

    private fun copyAssetDir(assetPath: String, dest: File) {
        val children = assets.list(assetPath)
        if (children != null && children.isNotEmpty()) {
            dest.mkdirs()
            for (name in children) {
                copyAssetDir("$assetPath/$name", File(dest, name))
            }
        } else {
            try {
                assets.open(assetPath).use { input ->
                    dest.parentFile?.mkdirs()
                    FileOutputStream(dest).use { out -> input.copyTo(out) }
                }
            } catch (e: IOException) {
                dest.mkdirs() // it was an empty folder
            }
        }
    }

    // ---------------- stage switching (always run on `worker`) ----------------

    // Starts listening for the wake word. Right after Google (or Vosk) finished listening to a
    // command the microphone can be busy for a moment, so we try again a few times.
    private fun startWake(attempt: Int = 0) {
        try {
            stopListening()
            val m = model ?: return
            val r = Recognizer(m, 16000.0f, wakeGrammar(wakeWord()))
            r.setWords(true) // also give us confidence and timing for every word
            val s = SpeechService(r, 16000.0f) // fails if the microphone is still busy
            recognizer = r
            speechService = s
            mode = Mode.WAKE
            s.startListening(wakeListener)
            val extra = if (lastCommand.isNotEmpty()) "  |  last: $lastCommand" else ""
            updateNotification("Listening for \"${wakeWord().replaceFirstChar { it.uppercase() }}\"$extra")
        } catch (e: Exception) {
            stopListening()
            if (attempt < 8) {
                updateNotification("Microphone busy, trying again...")
                try {
                    Thread.sleep(600)
                } catch (ie: InterruptedException) {
                    return
                }
                startWake(attempt + 1)
            } else {
                updateNotification("Error: can't open the microphone (${e.message}). Press STOP then START.")
            }
        }
    }

    // Picks the listening engine for the command: Google (accurate) or Vosk (offline fallback).
    private fun startCommand() {
        if (engineIsGoogle()) startGoogleCommand() else startVoskCommand()
    }

    private fun engineIsGoogle(): Boolean =
        getSharedPreferences("luna", MODE_PRIVATE).getString("engine", "google") == "google" &&
            SpeechRecognizer.isRecognitionAvailable(this)

    private fun startVoskCommand() {
        try {
            stopListening()
            val m = model ?: return
            val r = Recognizer(m, 16000.0f) // full vocabulary this time
            val s = SpeechService(r, 16000.0f)
            recognizer = r
            speechService = s
            mode = Mode.COMMAND
            s.startListening(commandListener, 10000) // give up after 10 seconds
            buzzOnce() // "ready, say your command"
            updateNotification("Listening (offline)... say your command")
        } catch (e: Exception) {
            updateNotification("Error: ${e.message}")
        }
    }

    // ---- Google speech recognizer for the command (much more accurate than Vosk small) ----

    private fun startGoogleCommand() {
        stopListening() // let go of the microphone first (Vosk was using it)
        mode = Mode.COMMAND
        updateNotification("Starting to listen...")
        main.post {
            try {
                destroyGoogle()
                val r = SpeechRecognizer.createSpeechRecognizer(this)
                googleRec = r
                r.setRecognitionListener(googleListener)
                val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN") // Indian English
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                    // Don't cut me off when I pause for a moment in a long sentence.
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                    putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
                }
                r.startListening(i)
                main.postDelayed(googleTimeout, 25000) // safety: never get stuck
            } catch (e: Exception) {
                Log.e("Luna", "Google speech failed to start: ${e.message}")
                worker.execute { startVoskCommand() }
            }
        }
    }

    private fun destroyGoogle() {
        try {
            googleRec?.cancel()
            googleRec?.destroy()
        } catch (e: Exception) {
            // ignore
        }
        googleRec = null
    }

    private val googleListener = object : android.speech.RecognitionListener {
        override fun onReadyForSpeech(params: android.os.Bundle?) {
            buzzOnce() // NOW it is listening: speak your command
            updateNotification("Listening... say your command")
        }

        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: android.os.Bundle?) {}

        override fun onPartialResults(partialResults: android.os.Bundle?) {
            if (mode != Mode.COMMAND) return
            val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!t.isNullOrBlank()) updateNotification("Hearing: $t")
        }

        override fun onResults(results: android.os.Bundle?) {
            main.removeCallbacks(googleTimeout)
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
            destroyGoogle() // release the microphone before Vosk takes it back
            if (mode != Mode.COMMAND) return
            val best = list.firstOrNull()?.trim().orEmpty()
            if (best.isBlank()) {
                mode = Mode.IDLE
                worker.execute { startWake() }
                return
            }
            // Give the brain all alternatives so it can pick the one that makes sense.
            val brainInput = if (list.size > 1) {
                "Speech recognizer alternatives (best guess first):\n" +
                    list.take(3).mapIndexed { n, t -> "${n + 1}. $t" }.joinToString("\n")
            } else best
            finishCommand(best, brainInput)
        }

        override fun onError(error: Int) {
            main.removeCallbacks(googleTimeout)
            destroyGoogle()
            if (mode != Mode.COMMAND) return
            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                // You said nothing (or it was not understood): just go back to waiting for "Luna".
                mode = Mode.IDLE
                worker.execute { startWake() }
            } else {
                // No internet, Google busy, etc: use the offline listener instead.
                Log.e("Luna", "Google speech error $error, using Vosk")
                updateNotification("Google speech error $error, using offline")
                worker.execute { startVoskCommand() }
            }
        }
    }

    // Safely releases the microphone and the recognizer.
    private fun stopListening() {
        mode = Mode.IDLE
        try {
            speechService?.cancel()
            speechService?.shutdown()
        } catch (e: Exception) {
            // ignore
        }
        try {
            recognizer?.close()
        } catch (e: Exception) {
            // ignore
        }
        speechService = null
        recognizer = null
    }

    // ---------------- stage 1: wake word ----------------

    // Only FINAL results count (after you stop talking), never half-heard guesses.
    private val wakeListener = object : RecognitionListener {
        override fun onPartialResult(hypothesis: String?) = checkPartial(hypothesis)
        override fun onResult(hypothesis: String?) = checkForLuna(hypothesis)
        override fun onFinalResult(hypothesis: String?) {}
        override fun onError(exception: Exception?) {
            updateNotification("Error: ${exception?.message}")
        }
        override fun onTimeout() {}
    }

    @Volatile private var lastPartialWrite = 0L

    // FAST PATH: wakes as soon as the half-heard phrase is exactly the wake word.
    // Used on NORMAL and LOOSE (not STRICT), and not while a video or music is playing
    // (then we wait for the full, checked result below).
    private fun checkPartial(hypothesis: String?) {
        if (mode != Mode.WAKE) return
        val t = textOf(hypothesis, "partial").trim()
        val now = System.currentTimeMillis()
        val prefs = getSharedPreferences("luna", MODE_PRIVATE)
        if (t.isNotBlank() && now - lastPartialWrite > 700) {
            lastPartialWrite = now
            prefs.edit().putString("wake_heard", t).putLong("wake_heard_time", now).apply()
        }
        if (t != wakeWord()) return
        val sens = prefs.getString("wake_sens", "normal")
        if (sens == "strict") return
        val playing = (getSystemService(AUDIO_SERVICE) as AudioManager).isMusicActive
        if (playing && sens != "loose") return
        if (now - lastWakeAt < 2000) return
        prefs.edit().putString("wake_debug", "heard \"$t\" (fast path)\n=> WOKE").apply()
        lastWakeAt = now
        mode = Mode.IDLE
        worker.execute { startCommand() }
    }

    // The wake word is fixed: "luna".
    private fun wakeWord(): String = "luna"

    // The wake word plus a FEW decoys that sound nothing like it. Decoys catch random noise
    // so it doesn't get forced into the wake word.
    private fun wakeGrammar(word: String): String {
        val decoys = listOf("lunar", "lunch", "tuna", "moon", "look", "new", "no")
        return (listOf(word) + decoys + "[unk]").joinToString(", ", "[", "]") { "\"$it\"" }
    }

    // Wakes only if ALL of these are true:
    //  - the whole phrase was exactly the single wake word (not the word inside a sentence)
    //  - the word was confident enough (stricter while a video/music is playing)
    //  - the word lasted a natural length
    //  - it has been at least 2 seconds since the last wake
    private fun checkForLuna(hypothesis: String?) {
        if (mode != Mode.WAKE) return
        val json = try { JSONObject(hypothesis ?: "{}") } catch (e: Exception) { return }
        val text = json.optString("text", "").trim()
        val word = wakeWord()
        val prefs = getSharedPreferences("luna", MODE_PRIVATE)
        if (text.isBlank() || text == "[unk]") return
        prefs.edit().putString("wake_heard", text).putLong("wake_heard_time", System.currentTimeMillis()).apply()
        if (!text.contains(word)) {
            // Something else was heard (a decoy word). Remember it so you can see it in the app.
            prefs.edit().putString("wake_other", text).apply()
            return
        }

        val words = json.optJSONArray("result")
        var conf = 0.0
        var dur = 0.0
        if (words != null && words.length() == 1) {
            val w = words.getJSONObject(0)
            conf = w.optDouble("conf", 0.0)
            dur = w.optDouble("end", 0.0) - w.optDouble("start", 0.0)
        }

        val base = when (prefs.getString("wake_sens", "normal")) {
            "strict" -> 0.65
            "loose" -> 0.0
            else -> 0.35
        }
        val playing = (getSystemService(AUDIO_SERVICE) as AudioManager).isMusicActive
        val need = if (playing) minOf(0.95, base + 0.2) else base
        val sinceLast = System.currentTimeMillis() - lastWakeAt

        val reason = when {
            text != word || words == null || words.length() != 1 -> "not only the word $word"
            conf < need -> "confidence too low"
            dur < 0.15 || dur > 1.8 -> "odd word length"
            sinceLast < 2000 -> "too soon after last wake"
            else -> ""
        }
        val accepted = reason.isEmpty()

        prefs.edit().putString(
            "wake_debug",
            "heard \"$text\"  conf ${"%.2f".format(conf)} (need ${"%.2f".format(need)})  " +
                "len ${"%.2f".format(dur)}s  media=${if (playing) "yes" else "no"}\n" +
                if (accepted) "=> WOKE" else "=> ignored: $reason"
        ).apply()

        if (!accepted) return
        lastWakeAt = System.currentTimeMillis()
        mode = Mode.IDLE // so we don't trigger twice
        worker.execute { startCommand() }
    }

    // ---------------- stage 2: the command ----------------

    private val commandListener = object : RecognitionListener {
        override fun onPartialResult(hypothesis: String?) {
            if (mode != Mode.COMMAND) return
            val t = textOf(hypothesis, "partial")
            if (t.isNotBlank()) updateNotification("Hearing: $t")
        }

        override fun onResult(hypothesis: String?) = finishCommand(textOf(hypothesis, "text"))
        override fun onFinalResult(hypothesis: String?) = finishCommand(textOf(hypothesis, "text"))

        override fun onError(exception: Exception?) {
            updateNotification("Error: ${exception?.message}")
        }

        override fun onTimeout() {
            if (mode != Mode.COMMAND) return
            mode = Mode.IDLE
            worker.execute { startWake() }
        }
    }

    private fun finishCommand(text: String, brainInput: String = text) {
        if (mode != Mode.COMMAND) return
        if (text.isBlank()) return // silence so far, keep waiting (until the 10 s limit)
        mode = Mode.IDLE
        buzzTwice() // "got it"
        lastCommand = text
        getSharedPreferences("luna", MODE_PRIVATE).edit()
            .putString("last_command", text)
            .putLong("last_time", System.currentTimeMillis())
            .apply()
        onCommand(text, brainInput)
        worker.execute { startWake() }
    }

    // An action waiting for your YES / NO (only calls and messages need it).
    @Volatile private var pending: Brain.Action? = null
    @Volatile private var pendingText = ""

    // One spoken sentence can hold several actions ("multi").
    private fun stepsOf(a: Brain.Action): List<Brain.Action> {
        if (a.action != "multi") return listOf(a)
        val arr = a.params.optJSONArray("steps") ?: return emptyList()
        return (0 until arr.length()).map {
            val st = arr.getJSONObject(it)
            Brain.Action(st.optString("action", "unknown"), st.optJSONObject("params") ?: JSONObject(), "", 0)
        }
    }

    private fun needsConfirm(a: Brain.Action) =
        stepsOf(a).any { it.action == "call" || it.action == "send_sms" || it.action == "send_whatsapp" }

    private fun describeOne(a: Brain.Action): String {
        val p = a.params
        return when (a.action) {
            "call" -> "call ${p.optString("contact")}"
            "send_sms" -> "SMS to ${p.optString("contact")}: ${p.optString("message")}"
            "send_whatsapp" -> "WhatsApp to ${p.optString("contact")}: ${p.optString("message")}"
            "open_app" -> "open ${p.optString("app")}"
            else -> a.action
        }
    }

    private fun describe(a: Brain.Action): String = stepsOf(a).joinToString("  >  ") { describeOne(it) }

    // Phase 4: ask the brain (freellmapi) what the words mean.
    // Runs on its own thread so Luna can go back to listening right away.
    private fun onCommand(text: String, brainInput: String = text) {
        Log.i("Luna", "Command heard: $text")
        brainExecutor.execute {
            try {
                // Several commands in one sentence? Cut it up and ask the AI about each part.
                val parts = CommandSplitter.split(text)
                val a = if (parts.size > 1) askEach(parts) else Brain.askWithPrefs(this, brainInput)
                val summary = "${a.action} ${a.params}"
                Log.i("Luna", "Brain says: $summary (${a.millis} ms)")
                getSharedPreferences("luna", MODE_PRIVATE).edit()
                    .putString("last_action", "$summary  [${a.millis} ms]")
                    .apply()

                // Phase 7: calls and messages wait for your spoken YES, so a misheard
                // name or text can't cause trouble.
                val confirmOn = getSharedPreferences("luna", MODE_PRIVATE).getBoolean("confirm", true)
                if (confirmOn && needsConfirm(a)) {
                    pending = a
                    pendingText = text
                    worker.execute { startConfirm(describe(a)) }
                    return@execute
                }
                runAction(text, a, summary)
            } catch (e: Exception) {
                Log.e("Luna", "Brain error", e)
                getSharedPreferences("luna", MODE_PRIVATE).edit()
                    .putString("last_action", "ERROR: ${e.message}")
                    .apply()
                updateNotification("Brain error: ${e.message}")
                buzzLong() // "something went wrong"
            }
        }
    }

    // One AI question per part, then glue the answers into one "multi" plan.
    private fun askEach(parts: List<String>): Brain.Action {
        val started = System.currentTimeMillis()
        val steps = JSONArray()
        for (part in parts.take(5)) {
            val one = Brain.askWithPrefs(this, part)
            if (one.action == "multi") {
                val inner = one.params.optJSONArray("steps")
                if (inner != null) for (k in 0 until inner.length()) steps.put(inner.get(k))
            } else {
                steps.put(JSONObject().put("action", one.action).put("params", one.params))
            }
        }
        return Brain.Action("multi", JSONObject().put("steps", steps), "", System.currentTimeMillis() - started)
    }

    // Phase 5: actually DO the action.
    private fun runAction(text: String, a: Brain.Action, summary: String) {
        try {
            val result = Executor.run(applicationContext, a)
            getSharedPreferences("luna", MODE_PRIVATE).edit()
                .putString("last_action", "$summary  =>  $result  [${a.millis} ms]")
                .apply()
            updateNotification("\"$text\" -> $result")
        } catch (e: Exception) {
            Log.e("Luna", "Could not do it", e)
            getSharedPreferences("luna", MODE_PRIVATE).edit()
                .putString("last_action", "$summary  =>  FAILED: ${e.message}")
                .apply()
            updateNotification("Couldn't do it: ${e.message}")
            buzzLong()
        }
    }

    // ---------------- confirmation: say YES or NO ----------------

    private fun startConfirm(desc: String) {
        try {
            stopListening()
            val m = model ?: return
            val r = Recognizer(m, 16000.0f, CONFIRM_GRAMMAR) // only yes/no style words
            val s = SpeechService(r, 16000.0f)
            recognizer = r
            speechService = s
            mode = Mode.CONFIRM
            s.startListening(confirmListener, 8000) // 8 seconds to answer
            buzzTwice()
            updateNotification("Say YES to confirm: $desc   (or say NO)")
        } catch (e: Exception) {
            pending = null
            updateNotification("Error: ${e.message}")
            worker.execute { startWake() }
        }
    }

    private val confirmListener = object : RecognitionListener {
        override fun onPartialResult(hypothesis: String?) {}
        override fun onResult(hypothesis: String?) = handleConfirm(textOf(hypothesis, "text"))
        override fun onFinalResult(hypothesis: String?) = handleConfirm(textOf(hypothesis, "text"))
        override fun onError(exception: Exception?) = cancelPending("error")
        override fun onTimeout() = cancelPending("no answer")
    }

    private fun handleConfirm(t: String) {
        if (mode != Mode.CONFIRM || t.isBlank()) return
        val words = t.split(" ")
        val no = words.any { it in setOf("no", "nope", "cancel", "stop") }
        val yes = words.any { it in setOf("yes", "yeah", "yep", "confirm", "send", "okay", "sure") }
        if (no) {
            cancelPending("you said no")
        } else if (yes) {
            mode = Mode.IDLE
            val a = pending
            val txt = pendingText
            pending = null
            buzzTwice()
            if (a != null) brainExecutor.execute { runAction(txt, a, "${a.action} ${a.params}") }
            worker.execute { startWake() }
        }
    }

    private fun cancelPending(why: String) {
        if (mode != Mode.CONFIRM) return
        mode = Mode.IDLE
        val a = pending
        pending = null
        updateNotification("Cancelled ($why): ${if (a != null) describe(a) else ""}")
        worker.execute { startWake() }
    }

    // Vosk gives answers like {"text" : "open youtube"} - this pulls out the words.
    private fun textOf(json: String?, key: String): String =
        try {
            JSONObject(json ?: "{}").optString(key, "")
        } catch (e: Exception) {
            ""
        }

    // ---------------- feedback ----------------

    private fun buzzOnce() {
        val v = getSystemService(Vibrator::class.java)
        v?.vibrate(VibrationEffect.createOneShot(150, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    private fun buzzTwice() {
        val v = getSystemService(Vibrator::class.java)
        v?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 80, 80, 80), -1))
    }

    private fun buzzLong() {
        val v = getSystemService(Vibrator::class.java)
        v?.vibrate(VibrationEffect.createOneShot(600, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    override fun onDestroy() {
        mode = Mode.IDLE
        main.removeCallbacks(googleTimeout)
        destroyGoogle()
        worker.shutdownNow()
        brainExecutor.shutdownNow()
        stopListening()
        try {
            model?.close()
        } catch (e: Exception) {
            // ignore
        }
        model = null
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            // ignore
        }
        wakeLock = null
        super.onDestroy()
    }

    // ---------------- notification helpers ----------------

    private fun createNotificationChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "Luna", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Luna")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    0, "Talk now",
                    PendingIntent.getForegroundService(
                        this, 7,
                        Intent(this, LunaService::class.java).setAction(ACTION_TALK),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                ).build()
            )
            .build()

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        private const val CHANNEL_ID = "luna_channel"
        private const val NOTIF_ID = 1
        const val ACTION_TALK = "com.abhi.luna.TALK"
        private const val CONFIRM_GRAMMAR =
            "[\"yes\", \"yeah\", \"yep\", \"confirm\", \"send\", \"okay\", \"sure\", " +
                "\"no\", \"nope\", \"cancel\", \"stop\", \"[unk]\"]"
    }
}
