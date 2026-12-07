package com.lans.chat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * 聊天期间的前台服务：只负责「进程别被回收 + 通知栏可见」。
 *
 * 会话状态仍然在 ViewModel 里，服务不持有 Socket，避免出现两份真相。
 * 注意：Android 14+ 的 dataSync 前台服务有每日累计时长限制，
 * 长时间挂机可能被系统停止，这是系统策略，不是本服务的缺陷。
 */
class ChatForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "局域网聊天进行中"
        startForeground(NOTIFICATION_ID, buildNotification(text))
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "聊天连接",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "保持局域网聊天连接"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("局域网聊天")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openApp)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "lanchat_session"
        const val NOTIFICATION_ID = 1001
        const val EXTRA_TEXT = "text"

        fun intent(context: android.content.Context, text: String): Intent =
            Intent(context, ChatForegroundService::class.java).putExtra(EXTRA_TEXT, text)
    }
}
