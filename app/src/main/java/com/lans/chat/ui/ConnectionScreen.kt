package com.lans.chat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lans.chat.core.discovery.DiscoveryProtocol.DiscoveredRoom

/** 口令留空时会静默降级到内置口令，必须当场说清楚。 */
private const val DEFAULT_PASSPHRASE_HINT = "口令为空会使用内置口令，同网段任何设备都能加入"

/**
 * 连接页：创建 / 加入两个动作，共用昵称与口令。
 *
 * 房主和客户端填的是同一套东西（昵称、口令），只有最后一个动作不同，
 * 所以不做两张表单——两个 tab 切换的只是下半部分。
 */
@Composable
fun ConnectionScreen(
    busy: Boolean,
    scanning: Boolean,
    rooms: List<DiscoveredRoom>,
    onHost: (nickname: String, passphrase: String, maxPeers: Int) -> Unit,
    onJoin: (hostIp: String, nickname: String, passphrase: String) -> Unit,
    onScan: (passphrase: String) -> Unit,
    onRequestKeepAlive: () -> Unit,
) {
    var nickname by rememberSaveable { mutableStateOf("用户${(100..999).random()}") }
    var passphrase by rememberSaveable { mutableStateOf("") }
    var hostIp by rememberSaveable { mutableStateOf("") }
    var maxPeers by rememberSaveable { mutableIntStateOf(4) }
    var hosting by rememberSaveable { mutableStateOf(true) }
    var showPassphrase by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("开始聊天", style = MaterialTheme.typography.headlineSmall)
        Text(
            "两台设备连同一个 Wi-Fi 就能互发消息，不经过任何服务器。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        ModeTabs(hosting = hosting, onSelect = { hosting = it })

        OutlinedTextField(
            value = nickname,
            onValueChange = { nickname = it.take(24) },
            label = { Text("昵称") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = passphrase,
            onValueChange = { passphrase = it },
            label = { Text("口令") },
            singleLine = true,
            visualTransformation = if (showPassphrase) VisualTransformation.None
            else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { showPassphrase = !showPassphrase }) {
                    Text(if (showPassphrase) "隐藏" else "显示")
                }
            },
            supportingText = {
                Text(
                    if (passphrase.isBlank()) DEFAULT_PASSPHRASE_HINT
                    else "对方填同样的口令才能进来",
                    color = if (passphrase.isBlank()) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            isError = passphrase.isBlank(),
            modifier = Modifier.fillMaxWidth(),
        )

        HorizontalDivider()

        if (hosting) {
            PeerCountRow(value = maxPeers, onChange = { maxPeers = it })
            Button(
                onClick = { onHost(nickname.trim(), passphrase, maxPeers) },
                enabled = !busy && nickname.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (busy) "正在开启…" else "开启房间") }
            Text(
                "开启后顶部会显示本机地址，把它告诉对方。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = hostIp,
                    onValueChange = { hostIp = it.take(64) },
                    label = { Text("房主 IP") },
                    placeholder = { Text("192.168.1.5") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { onScan(passphrase) },
                    enabled = !busy && !scanning,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                ) { Text(if (scanning) "扫描中" else "扫描") }
            }
            Button(
                onClick = { onJoin(hostIp.trim(), nickname.trim(), passphrase) },
                enabled = !busy && nickname.isNotBlank() && hostIp.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (busy) "正在连接…" else "连接") }

            TextButton(onClick = onRequestKeepAlive, modifier = Modifier.fillMaxWidth()) {
                Text("提升后台保活（加入电池优化白名单）")
            }

            if (scanning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (rooms.isNotEmpty()) {
                Text(
                    "扫到 ${rooms.size} 个房间（需要相同口令）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                rooms.forEach { room ->
                    DiscoveredRoomRow(
                        room = room,
                        enabled = !busy,
                        onClick = {
                            hostIp = room.hostAddress
                            onJoin(room.hostAddress, nickname.trim(), passphrase)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun DiscoveredRoomRow(
    room: DiscoveredRoom,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    room.nickname.ifBlank { "未命名房间" },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                )
                Text(
                    "${room.hostAddress} · ${room.peerCount} 人在线",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                "加入",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun ModeTabs(hosting: Boolean, onSelect: (Boolean) -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(4.dp)) {
            TabPill("创建房间", hosting) { onSelect(true) }
            TabPill("加入房间", !hosting) { onSelect(false) }
        }
    }
}

@Composable
private fun RowScope.TabPill(text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        modifier = Modifier
            .weight(1f)
            .clip(shape)
            .background(
                if (selected) MaterialTheme.colorScheme.surface else androidx.compose.ui.graphics.Color.Transparent
            )
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PeerCountRow(value: Int, onChange: (Int) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            Text(
                "最多几人",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("$value 人", style = MaterialTheme.typography.titleMedium)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepButton("−", enabled = value > 2) { onChange(value - 1) }
            Text(
                "$value",
                modifier = Modifier.width(40.dp),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleMedium,
            )
            StepButton("+", enabled = value < 8) { onChange(value + 1) }
        }
    }
}

@Composable
private fun StepButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .width(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Box(Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                label,
                style = MaterialTheme.typography.titleMedium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
            )
        }
    }
}
