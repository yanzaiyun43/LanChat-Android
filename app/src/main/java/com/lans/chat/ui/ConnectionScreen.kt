package com.lans.chat.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lans.chat.core.discovery.DiscoveryProtocol.DiscoveredRoom
import com.lans.chat.ui.motion.Motion
import com.lans.chat.ui.motion.pressScale
import com.lans.chat.ui.term.TermButton
import com.lans.chat.ui.term.TermCorner
import com.lans.chat.ui.term.TermField
import com.lans.chat.ui.term.TermGhostButton
import com.lans.chat.ui.term.TermInfoRow
import com.lans.chat.ui.term.TermNote
import com.lans.chat.ui.term.TermSegmented
import com.lans.chat.ui.term.TermTone

/** 口令留空会静默降级到内置口令，必须当场说清楚。 */
private const val DEFAULT_PASSPHRASE_HINT = "口令为空则使用内置口令，同网段任何设备都能加入"

/**
 * 连接页，形态是一块终端会话：
 *
 * ```
 * lanchat ~ join
 * type     ▸ [开房][入房]
 * nick     ▸ 用户318
 * pass     ▸ ******
 * ```
 *
 * 不做「标题 + 说明 + 卡片表单」那套：在这个界面里，说明文字就是提示行，
 * 输入框就是字段行，按钮就是一个框。
 */
@Composable
fun ConnectionScreen(
    busy: Boolean,
    scanning: Boolean,
    localIp: String,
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
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 会话抬头：一行命令 + 一句范围说明
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "lanchat",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    " ~ ${if (hosting) "host" else "join"}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TermNote("同一 Wi-Fi 直连，不经过任何服务器")
        }

        TermSegmented(
            left = "开房",
            right = "入房",
            leftSelected = hosting,
            onSelect = { hosting = it },
        )

        TermField(
            label = "nick",
            value = nickname,
            onValueChange = { nickname = it.take(24) },
            placeholder = "必填",
        )

        TermField(
            label = "pass",
            value = passphrase,
            onValueChange = { passphrase = it },
            placeholder = "留空则用内置口令",
            suffix = {
                TermGhostButton(
                    label = if (showPassphrase) "隐藏" else "显示",
                    onClick = { showPassphrase = !showPassphrase },
                )
            },
        )
        // 口令为空是危险状态：用琥珀色 `!` 提示，不用红底横幅
        if (passphrase.isBlank()) {
            TermNote(DEFAULT_PASSPHRASE_HINT, tone = TermTone.Secondary)
        }

        HorizontalRule()

        AnimatedContent(
            targetState = hosting,
            transitionSpec = {
                val enter = spring<androidx.compose.ui.unit.IntOffset>(
                    dampingRatio = 0.85f,
                    stiffness = Spring.StiffnessMediumLow,
                )
                ((fadeIn(tween(Motion.Base, easing = Motion.Decelerate)) + slideInVertically(enter) { it / 16 })
                    .togetherWith(fadeOut(tween(Motion.Fast)) + slideOutVertically(tween(Motion.Fast)) { -it / 20 }))
                    .using(SizeTransform(clip = false))
            },
            label = "mode",
        ) { isHosting ->
            if (isHosting) {
                HostSection(
                    busy = busy,
                    maxPeers = maxPeers,
                    localIp = localIp,
                    onMaxPeersChange = { maxPeers = it },
                    onHost = { onHost(nickname.trim(), passphrase, maxPeers) },
                    nicknameReady = nickname.isNotBlank(),
                )
            } else {
                JoinSection(
                    busy = busy,
                    scanning = scanning,
                    rooms = rooms,
                    hostIp = hostIp,
                    onHostIpChange = { hostIp = it.take(64) },
                    onScan = { onScan(passphrase) },
                    onJoin = { onJoin(hostIp.trim(), nickname.trim(), passphrase) },
                    onPickRoom = { room ->
                        hostIp = room.hostAddress
                        onJoin(room.hostAddress, nickname.trim(), passphrase)
                    },
                    onRequestKeepAlive = onRequestKeepAlive,
                    nicknameReady = nickname.isNotBlank(),
                )
            }
        }

        TermGhostButton(
            label = "keep-alive：加入电池优化白名单",
            onClick = onRequestKeepAlive,
        )
    }
}

/** 一条细分隔线，代替卡片之间的留白。 */
@Composable
private fun HorizontalRule() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outline))
}

@Composable
private fun HostSection(
    busy: Boolean,
    maxPeers: Int,
    localIp: String,
    onMaxPeersChange: (Int) -> Unit,
    onHost: () -> Unit,
    nicknameReady: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 人数用「− 4 +」的行内步进，像调参数而不是选商品
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "max",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(76.dp),
            )
            Text(
                "▸",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 8.dp),
            )
            StepCell("−", enabled = maxPeers > 2) { onMaxPeersChange(maxPeers - 1) }
            AnimatedContent(
                targetState = maxPeers,
                transitionSpec = {
                    val up = targetState > initialState
                    (fadeIn(tween(Motion.Fast)) + slideInVertically { if (up) it else -it })
                        .togetherWith(fadeOut(tween(Motion.Fast)) + slideOutVertically { if (up) -it else it })
                },
                label = "maxPeers",
            ) { count ->
                Text(
                    "$count",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.width(38.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
            StepCell("+", enabled = maxPeers < 8) { onMaxPeersChange(maxPeers + 1) }
            Text(
                " 人",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TermButton(
            label = if (busy) "开启中…" else "开 房",
            onClick = onHost,
            enabled = !busy && nicknameReady,
        )
        if (localIp.isNotBlank() && localIp != "127.0.0.1") {
            // 开热点时对方填的就是这个地址，直接写出来，不让人去翻顶栏
            TermInfoRow("addr", localIp)
        }
        TermNote("开房后把上面的地址和口令告诉对方；扫不到房间时让对方手填这个地址")
    }
}

/** 方框里的单个字符按钮，用来做数值增减。 */
@Composable
private fun StepCell(label: String, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val border = if (enabled) MaterialTheme.colorScheme.outline
    else MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
    Box(
        modifier = Modifier
            .width(30.dp)
            .height(30.dp)
            .pressScale(interaction, pressedScale = 0.92f)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .then(
                Modifier.background(
                    if (enabled) MaterialTheme.colorScheme.surfaceVariant else androidx.compose.ui.graphics.Color.Transparent,
                    RoundedCornerShape(TermCorner),
                )
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            color = if (enabled) MaterialTheme.colorScheme.primary else border,
        )
    }
}

@Composable
private fun JoinSection(
    busy: Boolean,
    scanning: Boolean,
    rooms: List<DiscoveredRoom>,
    hostIp: String,
    onHostIpChange: (String) -> Unit,
    onScan: () -> Unit,
    onJoin: () -> Unit,
    onPickRoom: (DiscoveredRoom) -> Unit,
    onRequestKeepAlive: () -> Unit,
    nicknameReady: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TermField(
            label = "host",
            value = hostIp,
            onValueChange = onHostIpChange,
            placeholder = "192.168.1.5",
            suffix = {
                TermGhostButton(
                    label = if (scanning) "扫描中..." else "扫描",
                    onClick = onScan,
                )
            },
        )

        // 扫描进度用一行点阵，不用转圈：转圈在这套界面里太「应用」了
        AnimatedVisibility(
            visible = scanning,
            enter = fadeIn(tween(Motion.Fast)) + expandVertically(tween(Motion.Base)),
            exit = fadeOut(tween(Motion.Fast)) + shrinkVertically(tween(Motion.Base)),
        ) {
            Text(
                "· · · 正在广播探测（UDP 9877）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }

        TermButton(
            label = if (busy) "连接中…" else "连 接",
            onClick = onJoin,
            enabled = !busy && nicknameReady && hostIp.isNotBlank(),
        )

        AnimatedVisibility(
            visible = rooms.isNotEmpty(),
            enter = fadeIn(tween(Motion.Base)) + expandVertically(spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)),
            exit = fadeOut(tween(Motion.Fast)) + shrinkVertically(tween(Motion.Base)),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TermNote("扫到 ${rooms.size} 个房间，需要相同口令")
                rooms.forEach { room ->
                    RoomRow(room = room, enabled = !busy, onClick = { onPickRoom(room) })
                }
            }
        }

        TermGhostButton(label = "keep-alive：加入电池优化白名单", onClick = onRequestKeepAlive)
    }
}

/** 一个可加入的房间就是一行：`192.168.1.5:9876  小红 2人  [入]`。 */
@Composable
private fun RoomRow(room: DiscoveredRoom, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressScale(interaction, pressedScale = 0.99f)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (enabled) 0.55f else 0.25f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            room.hostAddress,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            "  ${room.nickname.ifBlank { "未命名" }}  ${room.peerCount}人",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            "[入]",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}