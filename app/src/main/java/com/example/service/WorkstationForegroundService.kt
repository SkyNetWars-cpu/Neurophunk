package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.R

/**
 * Foreground service used only while user-initiated long-running operations
 * (GGUF model downloads, Silent Research, autonomous Worker steps) execute.
 */
class WorkstationForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        if (action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "NexusLocal"
        val body = intent?.getStringExtra(EXTRA_BODY) ?: "Выполняется фоновая операция…"
        startForeground(NOTIFICATION_ID, buildNotification(title, body))
        return START_NOT_STICKY
    }

    private fun buildNotification(title: String, body: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "nexus_workstation_channel"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_START = "nexus_fg_start"
        private const val ACTION_STOP = "nexus_fg_stop"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_BODY = "body"

        fun createChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_worker),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.notification_channel_worker_desc)
                }
                mgr.createNotificationChannel(channel)
            }
        }
    }
}
