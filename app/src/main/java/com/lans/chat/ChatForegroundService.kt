package com.lans.chat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * 聊天期间的前台服务：只负责「进程别被回收 + 通知栏可见 + Wi-Fi 别睡」。
 *
 * 会话状态仍然在 ViewModel 里，服务不持有 Socket，避免出现两份真相。
 *
 * 保活手段只做两件成本可控的事：前台服务 + Wi-Fi 高性能锁。
 * 不申请 PARTIAL_WAKE_LOCK——那会让 CPU 全程不休眠，耗电代价远大于聊天收益。
 *
 * 注意：Android 14+ 的 dataSync 前台服务有每日累计时长限制，
 * 长时间挂机可能被系统停止，这是系统策略，不是本服务的缺陷。
 */
class ChatForegroundService : Service() {

    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        wifiLock = acquireWifiLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "局域网聊天进行中"
        startForeground(NOTIFICATION_ID, buildNotification(text))
        // START_STICKY：被系统杀掉后重建，但没有 Intent，所以上面要给出默认文案
        return START_STICKY
    }

    override fun onDestroy() {
        wifiLock?.let { lock ->
            runCatching { if (lock.isHeld) lock.release() }
        }
        wifiLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** 让 Wi-Fi 在高负载下保持唤醒；拿不到锁不影响聊天，只是省电策略会早一点休眠。 */
    private fun acquireWifiLock(): WifiManager.WifiLock? = runCatching {
        val wifi = applicationContext.getSystemService(WifiManager::class.java) ?: return null
        wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "lanchat-wifi").apply {
            setReferenceCounted(false)
            acquire()
        }
    }.getOrNull()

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
        // 通知栏里直接给「断开」，不用切回应用才能退出
        val leave = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).apply {
                action = MainActivity.ACTION_LEAVE
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("局域网聊天")
            .setContentText(text)
            .setOngoing(true)
            // 重复调用 startForeground 时不要每换一段状态就响一次
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openApp)
            .addAction(0, "断开", leave)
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
