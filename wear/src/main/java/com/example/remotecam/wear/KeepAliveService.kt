package com.example.remotecam.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder

/** Keeps the watch app (and its microphone) alive while recording with the screen off. */
class KeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel("rc", "RemoteCam", NotificationManager.IMPORTANCE_LOW)
            )
            Notification.Builder(this, "rc")
        } else {
            Notification.Builder(this)
        }
        startForeground(
            1,
            builder.setContentTitle("RemoteCam")
                .setContentText("Recording sound...")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .build()
        )
        return START_NOT_STICKY
    }
}
