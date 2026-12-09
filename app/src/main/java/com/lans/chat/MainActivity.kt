package com.lans.chat

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.lans.chat.ui.ChatScreen
import com.lans.chat.ui.ChatViewModel
import com.lans.chat.ui.theme.LanChatTheme

/**
 * v3 的应用外壳：只做装配与权限申请，界面与状态都在 `ui` 包里。
 */
class MainActivity : ComponentActivity() {

    private val viewModel: ChatViewModel by viewModels()

    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* 拒绝也不影响聊天，只是通知不可见 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        askNotificationPermission()

        setContent {
            // 深浅色跟随系统；Android 12+ 用壁纸动态取色
            LanChatTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ChatScreen(viewModel)
                }
            }
        }
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        AppForeground.visible = true
        MessageNotifier.clear(this)
    }

    override fun onStop() {
        AppForeground.visible = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** 通知栏里的「断开」直接落到这里，不用用户自己找按钮。 */
    private fun handleIntent(intent: Intent?) {
        if (intent?.action == ACTION_LEAVE) {
            viewModel.leave()
            intent.action = null
        }
    }

    /** Android 13+ 前台服务的通知需要运行时授权，否则用户看不到「正在聊天」。 */
    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    companion object {
        const val ACTION_LEAVE = "com.lans.chat.action.LEAVE"
    }
}
