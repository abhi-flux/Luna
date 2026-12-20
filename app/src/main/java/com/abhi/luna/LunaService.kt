package com.abhi.luna

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// A "foreground service" is a background worker that Android lets keep running
// because it shows a notification. This is how Luna stays awake 24/7.
//
// Wake word with Vosk: we give the recognizer a tiny vocabulary, only the word
// "luna" plus "[unk]" (= anything else). So it only has to decide "is this Luna or not?"
class LunaService : Service(), RecognitionListener {

    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var speechService: SpeechService? = null

    @Volatile private var stopped = false
    private var triggered = false // so one "Luna" buzzes only once

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val first = buildNotification("Starting...")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, first)
        }

        if (speechService == null && !starting) {
            starting = true
            stopped = false
            // Loading the model is slow, so do it away from the main thread.
            Thread { startListening() }.start()
        }
        return START_STICKY // if Android kills us, ask it to restart us
    }

    private fun startListening() {
        try {
            updateNotification("Loading speech model... (first start takes a while)")
            val modelDir = prepareModel()
            if (stopped) return

            val m = Model(modelDir.absolutePath)
            val r = Recognizer(m, 16000.0f, "[\"luna\", \"[unk]\"]")
            val s = SpeechService(r, 16000.0f)
            model = m
            recognizer = r
            speechService = s
            s.startListening(this)
            updateNotification("Listening for \"Luna\"")
        } catch (e: Exception) {
            // Shows the real reason in the notification, so you can tell me.
            updateNotification("Error: ${e.message}")
        } finally {
            starting = false
        }
    }

    // The model lives inside the APK. Vosk needs it as normal files,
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

    // ---- Vosk calls these while it listens ----

    override fun onPartialResult(hypothesis: String?) {
        // Partial = "what I think I'm hearing right now". Fast, so we use it.
        if (!triggered && hypothesis?.contains("luna") == true) {
            triggered = true
            onWakeWord()
        }
    }

    override fun onResult(hypothesis: String?) {
        // A full sentence just finished. Backup check, then get ready for the next "Luna".
        if (!triggered && hypothesis?.contains("luna") == true) {
            onWakeWord()
        }
        triggered = false
    }

    override fun onFinalResult(hypothesis: String?) {
        triggered = false
    }

    override fun onError(exception: Exception?) {
        updateNotification("Error: ${exception?.message}")
    }

    override fun onTimeout() {}

    // The moment Luna hears her name.
    private fun onWakeWord() {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        updateNotification("Heard \"Luna\" at $time")
        buzz()
        // Phase 3 will start listening for your command right here.
    }

    private fun buzz() {
        val vibrator = getSystemService(Vibrator::class.java)
        vibrator?.vibrate(VibrationEffect.createOneShot(150, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    override fun onDestroy() {
        stopped = true
        try {
            speechService?.stop()
            speechService?.shutdown()
            recognizer?.close()
            model?.close()
        } catch (e: Exception) {
            // ignore: we are shutting down anyway
        }
        speechService = null
        recognizer = null
        model = null
        starting = false
        super.onDestroy()
    }

    // ---- notification helpers ----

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
            .build()

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        private const val CHANNEL_ID = "luna_channel"
        private const val NOTIF_ID = 1
        @Volatile private var starting = false
    }
}
