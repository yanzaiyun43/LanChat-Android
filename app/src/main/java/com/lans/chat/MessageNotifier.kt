package com.lans.chat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/** 应用是否在前台；后台收到消息才提醒，前台时界面自己会刷新。 */
object AppForeground {
    @Volatile
    var visible: Boolean = false
}

/**
 * 新消息提醒。
 *
 * 只发一条汇总通知（固定 ID），不按消息逐条弹：
 * 局域网聊天里连发十几条是常态，逐条通知会变成骚扰。
 */
object MessageNotifier {

    const val CHANNEL_ID = "lanchat_messages"
    private const val NOTIFICATION_ID = 2001

    fun ensureChannel(context: Context) {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "新消息",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply { description = "有新的聊天消息时提醒" }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    fun notifyMessage(context: Context, sender: String, text: String, unread: Int) {
        ensureChannel(context)
        val openApp = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val summary = if (unread > 1) "$sender 等 · $unread 条新消息" else sender
        val body = text.take(120)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(summary)
            .setContentText(body)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openApp)
            .build()
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, notification)
        }
    }

    fun clear(context: Context) {
        runCatching {
            context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        }
    }
}
