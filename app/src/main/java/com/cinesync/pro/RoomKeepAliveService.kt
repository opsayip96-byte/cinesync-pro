package com.cinesync.pro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Keeps the active watch-party room, ExoPlayer buffer, and global sync connection
 * alive when the user presses Home or switches to another app.
 */
class RoomKeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val roomCode = intent?.getStringExtra(EXTRA_ROOM_CODE).orEmpty()
        val role = intent?.getStringExtra(EXTRA_ROLE).orEmpty().ifBlank { "VIEWER" }
        val notif = buildNotification(roomCode, role)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // User cleared the app from Recents: stop keep-alive and wipe temp cache
        try {
            cacheDir.listFiles()?.forEach { f ->
                val n = f.name
                if (n.startsWith("voice_") || n.startsWith("play_voice_") ||
                    n.startsWith("chat_media_") || n.startsWith("enc_vid_") ||
                    n.startsWith("dl_enc_") || n.startsWith("dec_vid_") ||
                    n.startsWith("cinesync_sub_") || n == "cftunnel"
                ) {
                    f.deleteRecursively()
                }
            }
        } catch (_: Exception) {}
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    private fun buildNotification(roomCode: String, role: String): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Active Watch Room",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps your CineSync Pro movie room active in the background"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val contentIntent = PendingIntent.getActivity(this, 0, openIntent, piFlags)

        val title = if (roomCode.isNotBlank()) "CineSync Pro • Room $roomCode ($role)" else "CineSync Pro Active"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText("Watch party running in background • Tap to return")
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "cinesync_active_room"
        private const val NOTIF_ID = 7001
        private const val EXTRA_ROOM_CODE = "room_code"
        private const val EXTRA_ROLE = "role"
        private const val ACTION_STOP = "com.cinesync.pro.STOP_KEEP_ALIVE"

        fun start(context: Context, roomCode: String, isHost: Boolean) {
            try {
                val i = Intent(context, RoomKeepAliveService::class.java).apply {
                    putExtra(EXTRA_ROOM_CODE, roomCode)
                    putExtra(EXTRA_ROLE, if (isHost) "HOST" else "GUEST")
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(i)
                } else {
                    context.startService(i)
                }
            } catch (_: Exception) {}
        }

        fun stop(context: Context) {
            try {
                val i = Intent(context, RoomKeepAliveService::class.java).apply {
                    action = ACTION_STOP
                }
                context.startService(i)
            } catch (_: Exception) {}
        }
    }
}
