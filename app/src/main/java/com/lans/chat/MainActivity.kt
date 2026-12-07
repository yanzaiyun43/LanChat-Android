package com.lans.chat

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * v3 的应用外壳。
 *
 * 这一层只做装配：把领域用例的结果投影到界面。真正的界面（连接面板、消息列表、
 * 传输进度）在 tasks.md 的 F 阶段实现，传输适配在 E 阶段。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    SkeletonScreen()
                }
            }
        }
    }
}

@Composable
private fun SkeletonScreen() {
    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "局域网聊天 v3",
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                text = "工程骨架已就位：core 模块（协议与领域）可独立测试，界面与传输适配按 tasks.md 逐项接入。",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "尚未接入：连接面板 · 消息列表 · 文件传输 · 局域网扫描",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
