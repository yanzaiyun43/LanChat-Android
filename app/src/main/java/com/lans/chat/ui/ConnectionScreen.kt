package com.lans.chat.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lans.chat.core.discovery.DiscoveryProtocol.DiscoveredRoom
import com.lans.chat.ui.motion.Motion
import com.lans.chat.ui.motion.pressScale

/** 口令留空时会静默降级到内置口令，必须当场说清楚。 */
private const val DEFAULT_PASSPHRASE_HINT = "口令为空会使用内置口令，同网段任何设备都能加入"

/**
 * 连接页：创建 / 加入两个动作，共用昵称与口令。
 *
 * 房主和客户端填的是同一套东西（昵称、口令），只有最后一个动作不同，
 * 所以不做两张表单——两个 tab 切换的只是下半部分。
 * 页签的选中块现在会滑过去，而不是两个色块瞬间对调。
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

        val hintColor by animateColorAsState(
            targetValue = if (passphrase.isBlank()) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
            animationSpec = tween(Motion.Base, easing = Motion.Emphasized),
            label = "hintColor",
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
                    color = hintColor,
                )
            },
            isError = passphrase.isBlank(),
            modifier = Modifier.fillMaxWidth(),
        )

        HorizontalDivider()

        // 下半部分整体换页：创建是「我要等人」，加入是「我要找人」，不是同一件事的两种措辞
        AnimatedContent(
            targetState = hosting,
            transitionSpec = {
                val direction = if (targetState) 1 else -1
                val enter = spring<androidx.compose.ui.unit.IntOffset>(
                    dampingRatio = 0.85f,
                    stiffness = Spring.StiffnessMediumLow,
                )
                ((fadeIn(tween(Motion.Base, easing = Motion.Decelerate)) +
                    slideInVertically(enter) { it / 14 * direction } +
                    scaleIn(Motion.Gentle, initialScale = 0.98f))
                    .togetherWith(
                        fadeOut(tween(Motion.Fast, easing = Motion.Accelerate)) +
                            slideOutVertically(tween(Motion.Fast)) { -it / 20 * direction }
                    ))
                    .using(SizeTransform(clip = false))
            },
            label = "mode",
        ) { isHosting ->
            if (isHosting) {
                HostSection(
                    busy = busy,
                    maxPeers = maxPeers,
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
    }
}

@Composable
private fun HostSection(
    busy: Boolean,
    maxPeers: Int,
    onMaxPeersChange: (Int) -> Unit,
    onHost: () -> Unit,
    nicknameReady: Boolean,
) {
    val interaction = remember { MutableInteractionSource() }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PeerCountRow(value = maxPeers, onChange = onMaxPeersChange)
        Button(
            onClick = onHost,
            enabled = !busy && nicknameReady,
            interactionSource = interaction,
            modifier = Modifier.fillMaxWidth().pressScale(interaction),
        ) {
            AnimatedContent(
                targetState = busy,
                transitionSpec = {
                    (fadeIn(tween(Motion.Fast)) + slideInVertically { it / 2 })
                        .togetherWith(fadeOut(tween(Motion.Fast)) + slideOutVertically { -it / 2 })
                },
                label = "hostLabel",
            ) { starting -> Text(if (starting) "正在开启…" else "开启房间") }
        }
        Text(
            "开启后顶部会显示本机地址，把它告诉对方。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    val joinInteraction = remember { MutableInteractionSource() }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = hostIp,
                onValueChange = onHostIpChange,
                label = { Text("房主 IP") },
                placeholder = { Text("192.168.1.5") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.weight(1f),
            )
            ScanButton(scanning = scanning, enabled = !busy, onClick = onScan)
        }

        // 扫描进度条与「扫到了几个」都是条件出现的，用展开收起而不是硬插进布局
        AnimatedVisibility(
            visible = scanning,
            enter = fadeIn(tween(Motion.Fast)) + expandVertically(tween(Motion.Base)),
            exit = fadeOut(tween(Motion.Fast)) + shrinkVertically(tween(Motion.Base)),
        ) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        Button(
            onClick = onJoin,
            enabled = !busy && nicknameReady && hostIp.isNotBlank(),
            interactionSource = joinInteraction,
            modifier = Modifier.fillMaxWidth().pressScale(joinInteraction),
        ) {
            AnimatedContent(
                targetState = busy,
                transitionSpec = {
                    (fadeIn(tween(Motion.Fast)) + slideInVertically { it / 2 })
                        .togetherWith(fadeOut(tween(Motion.Fast)) + slideOutVertically { -it / 2 })
                },
                label = "joinLabel",
            ) { joining -> Text(if (joining) "正在连接…" else "连接") }
        }

        AnimatedVisibility(
            visible = rooms.isNotEmpty(),
            enter = fadeIn(tween(Motion.Base)) + expandVertically(spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)),
            exit = fadeOut(tween(Motion.Fast)) + shrinkVertically(tween(Motion.Base)),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "扫到 ${rooms.size} 个房间（需要相同口令）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                rooms.forEach { room ->
                    DiscoveredRoomRow(
                        room = room,
                        enabled = !busy,
                        onClick = { onPickRoom(room) },
                    )
                }
            }
        }

        TextButton(onClick = onRequestKeepAlive, modifier = Modifier.fillMaxWidth()) {
            Text("提升后台保活（加入电池优化白名单）")
        }
    }
}

/**
 * 扫描按钮：文字与转圈之间不是替换，而是交叉淡入。
 *
 * 扫描期间按钮仍然可点——重复扫描会重新发起，比让人干等一个灰按钮好。
 */
@Composable
private fun ScanButton(scanning: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        modifier = Modifier.pressScale(interaction),
    ) {
        AnimatedContent(
            targetState = scanning,
            transitionSpec = {
                (fadeIn(tween(Motion.Fast)) + scaleIn(Motion.Gentle, initialScale = 0.9f))
                    .togetherWith(fadeOut(tween(Motion.Fast)))
            },
            label = "scanLabel",
        ) { isScanning ->
            if (isScanning) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = LocalContentColor.current,
                    )
                    Text("扫描中")
                }
            } else {
                Text("扫描")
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
    val interaction = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        interactionSource = interaction,
        modifier = Modifier.fillMaxWidth().pressScale(interaction, pressedScale = 0.985f),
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

/**
 * 两段式页签 + 会滑动的选中块。
 *
 * 之前是「点一下，两个色块立刻对调」，没有任何过程，所以显得僵。
 * 这里只用一个位移量：选中块滑到目标位置，文字颜色同步过渡。
 */
@Composable
private fun ModeTabs(hosting: Boolean, onSelect: (Boolean) -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().height(48.dp).padding(4.dp),
        ) {
            val half = maxWidth / 2
            val thumbOffset by animateDpAsState(
                targetValue = if (hosting) 0.dp else half,
                animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
                label = "tabThumb",
            )
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .width(half)
                    .fillMaxHeight()
                    .padding(2.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface),
            )
            Row(Modifier.fillMaxSize()) {
                TabPill(
                    text = "创建房间",
                    selected = hosting,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = { onSelect(true) },
                )
                TabPill(
                    text = "加入房间",
                    selected = !hosting,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = { onSelect(false) },
                )
            }
        }
    }
}

@Composable
private fun TabPill(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val color by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(Motion.Base, easing = Motion.Emphasized),
        label = "tabColor",
    )
    Box(
        modifier = modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = color)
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
            AnimatedContent(
                targetState = value,
                transitionSpec = { countTransition() },
                label = "peerCount",
            ) { count ->
                Text("$count 人", style = MaterialTheme.typography.titleMedium)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepButton("−", enabled = value > 2) { onChange(value - 1) }
            Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
                AnimatedContent(
                    targetState = value,
                    transitionSpec = { countTransition() },
                    label = "peerCountValue",
                ) { count ->
                    Text(
                        "$count",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            StepButton("+", enabled = value < 8) { onChange(value + 1) }
        }
    }
}

/** 数字增减：加号让新数字从下方推上来，减号反之，方向与手上的动作一致。 */
private fun AnimatedContentTransitionScope<Int>.countTransition(): ContentTransform {
    val up = targetState > initialState
    return (fadeIn(tween(Motion.Fast)) + slideInVertically { if (up) it else -it })
        .togetherWith(fadeOut(tween(Motion.Fast)) + slideOutVertically { if (up) -it else it })
}

@Composable
private fun StepButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val background by animateColorAsState(
        targetValue = if (enabled) MaterialTheme.colorScheme.surfaceVariant
        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        animationSpec = tween(Motion.Fast),
        label = "stepBg",
    )
    Box(
        modifier = Modifier
            .width(40.dp)
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .clickable(enabled = enabled, onClick = onClick)
            .pressScale(interaction),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
        )
    }
}
