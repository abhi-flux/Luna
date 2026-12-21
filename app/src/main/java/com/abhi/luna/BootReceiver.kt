package com.abhi.luna

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

// Runs by itself after the phone reboots (or after Alfred is updated).
// Android 15 does NOT allow a microphone service to start from boot,
// so instead we show a notification. One tap on it restarts Alfred.
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        val a = intent.action
        if (a != Intent.ACTION_BOOT_COMPLETED && a != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!Reliability.isWanted(ctx)) return

        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("luna_boot", "Alfred restart", NotificationManager.IMPORTANCE_HIGH)
        )

        val open = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("autostart", true)
        val pi = PendingIntent.getActivity(
            ctx, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val n = Notification.Builder(ctx, "luna_boot")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Alfred is asleep")
            .setContentText("Tap to wake Alfred up")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(1001, n)
    }
}
