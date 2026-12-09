package com.lans.chat.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lans.chat.core.transport.ChatMessage
import com.lans.chat.core.transport.FileRef
import com.lans.chat.core.transport.MessageKind
import com.lans.chat.core.transport.TransferProgress
import com.lans.chat.core.transport.TransferStatus
import com.lans.chat.core.transport.formatSize
import com.lans.chat.ui.motion.Motion
import com.lans.chat.ui.motion.pressScale
import kotlinx.coroutines.launch

/** 气泡最多占消息区宽度的这么多：横屏与平板上不再是一根竖条。 */
private const val BUBBLE_WIDTH_FRACTION = 0.78f

/** 判定「贴着底部」的容差：最后两屏内都算在底部，避免一行高度差导致误判。 */
private const val BOTTOM_SLACK = 2

/**
 * 根页面：连接页与聊天页二选一，靠状态驱动，不引入导航库。
 *
 * 两页之间不是淡入淡出，而是「下一层从下方托起、上一层轻微退后」：
 * 淡出了解不了先后关系，用户会觉得两屏是同时换的，也就显得生硬。
 */
@Composable
fun ChatScreen(viewModel: ChatViewModel) {
    val state by viewModel.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.error) {
        state.error?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearError()
        }
    }
    LaunchedEffect(state.notice) {
        state.notice?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearNotice()
        }
    }

    // 聊天中按返回：先离开房间，而不是直接退出应用
    BackHandler(enabled = state.inChat) { viewModel.leave() }

    // 退出动画还在跑时 state 已经被清空，留一份快照，否则聊天页会在淡出时突然变空白
    var lastChatState by remember { mutableStateOf(state) }
    SideEffect { if (state.inChat) lastChatState = state }
    val chatState = if (state.inChat) state else lastChatState

    Scaffold(
        topBar = { AppTopBar(state = state, onLeave = viewModel::leave) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        AnimatedContent(
            targetState = state.inChat,
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            transitionSpec = {
                if (targetState) {
                    // 进房间：整页从下方托起 + 极轻微放大
                    (slideInVertically(
                        animationSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow),
                        initialOffsetY = { it / 16 },
                    ) + fadeIn(tween(Motion.Base, easing = Motion.Decelerate)) +
                        scaleIn(Motion.Gentle, initialScale = 0.96f))
                        .togetherWith(
                            fadeOut(tween(Motion.Fast, easing = Motion.Accelerate)) +
                                scaleOut(tween(Motion.Base, easing = Motion.Accelerate), targetScale = 1.03f)
                        )
                } else {
                    // 退房间：反向运动，让人知道「回到上一层」而不是「跳到别的页」
                    (fadeIn(tween(Motion.Base, easing = Motion.Decelerate)) +
                        scaleIn(Motion.Gentle, initialScale = 0.99f))
                        .togetherWith(
                            fadeOut(tween(Motion.Fast, easing = Motion.Accelerate)) +
                                slideOutVertically(
                                    animationSpec = tween(Motion.Slow, easing = Motion.Accelerate),
                                ) { it / 20 } +
                                scaleOut(tween(Motion.Slow, easing = Motion.Accelerate), targetScale = 1.02f)
                        )
                }
            },
            label = "root",
        ) { inChat ->
            if (inChat) {
                ConversationScreen(
                    state = chatState,
                    onSendText = viewModel::sendText,
                    onSendFile = viewModel::sendFile,
                    onOpenFile = viewModel::openFile,
                    onLeave = viewModel::leave,
                )
            } else {
                ConnectionScreen(
                    busy = state.busy,
                    scanning = state.scanning,
                    rooms = state.rooms,
                    onHost = viewModel::startHost,
                    onJoin = viewModel::joinRoom,
                    onScan = viewModel::scanRooms,
                    onRequestKeepAlive = viewModel::requestIgnoreBatteryOptimizations,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppTopBar(state: ChatUiState, onLeave: () -> Unit) {
    TopAppBar(
        title = {
            Column {
                Text("局域网聊天", style = MaterialTheme.typography.titleMedium)
                // 副标题随状态换（本地地址 / 房主地址），直接替换会闪一下
                AnimatedContent(
                    targetState = state.subtitle,
                    transitionSpec = {
                        (fadeIn(tween(Motion.Fast)) + slideInVertically { it / 2 })
                            .togetherWith(fadeOut(tween(Motion.Fast)) + slideOutVertically { -it / 2 })
                    },
                    label = "subtitle",
                ) { subtitle ->
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        actions = {
            AnimatedVisibility(
                visible = state.inChat,
                enter = fadeIn(tween(Motion.Fast)) + scaleIn(Motion.Gentle, initialScale = 0.85f),
                exit = fadeOut(tween(Motion.Fast)) + scaleOut(tween(Motion.Fast), targetScale = 0.85f),
            ) {
                TextButton(onClick = onLeave) { Text("断开") }
            }
        },
    )
}

@Composable
private fun ConversationScreen(
    state: ChatUiState,
    onSendText: (String) -> Unit,
    onSendFile: (android.net.Uri) -> Unit,
    onOpenFile: (FileRef) -> Unit,
    onLeave: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        // 三条横幅都是「有就滑出来、没有就收回去」，不用瞬间改高度把消息顶走
        AnimatedVisibility(
            visible = state.usingDefaultPassphrase,
            enter = expandVertically(spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)) +
                fadeIn(tween(Motion.Base)),
            exit = shrinkVertically(tween(Motion.Base, easing = Motion.Accelerate)) +
                fadeOut(tween(Motion.Fast)),
        ) { DefaultPassphraseStrip() }

        AnimatedVisibility(
            visible = state.members.isNotEmpty(),
            enter = expandVertically(spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)) +
                fadeIn(tween(Motion.Base)),
            exit = shrinkVertically(tween(Motion.Base, easing = Motion.Accelerate)) +
                fadeOut(tween(Motion.Fast)),
        ) { MemberStrip(state.members) }

        MessageList(
            messages = state.messages,
            transfers = state.transfers,
            receipts = state.receipts,
            onOpenFile = onOpenFile,
            modifier = Modifier.weight(1f),
        )

        // 输入栏和「已断开」不是同一块界面，高度也不同，交给 SizeTransform 做形变
        AnimatedContent(
            targetState = state.connected,
            transitionSpec = {
                val enter = spring<IntOffset>(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)
                val base = if (targetState) {
                    (fadeIn(tween(Motion.Base, easing = Motion.Decelerate)) + slideInVertically(enter) { it / 2 })
                        .togetherWith(fadeOut(tween(Motion.Fast)) + slideOutVertically { -it / 3 })
                } else {
                    (fadeIn(tween(Motion.Base, easing = Motion.Decelerate)) + slideInVertically(enter) { -it / 2 })
                        .togetherWith(fadeOut(tween(Motion.Fast)) + slideOutVertically { it / 3 })
                }
                base.using(SizeTransform(clip = false))
            },
            label = "composer",
        ) { connected ->
            if (connected) {
                Composer(onSendText = onSendText, onSendFile = onSendFile)
            } else {
                DisconnectedBar(reconnecting = state.reconnecting, onLeave = onLeave)
            }
        }
    }
}

@Composable
private fun DefaultPassphraseStrip() {
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Text(
            "未设口令：同网段任何设备都能加入",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun MemberStrip(members: List<MemberUi>) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(members, key = { it.id }) { member ->
                // 有人进来时其余胶囊向右让位，而不是瞬间重排
                MemberChip(
                    member = member,
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

@Composable
private fun MemberChip(member: MemberUi, modifier: Modifier = Modifier) {
    Surface(
        shape = CircleShape,
        color = if (member.isSelf) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(start = 4.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .background(
                        color = if (member.isSelf) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f),
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = member.name.take(1),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (member.isSelf) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(member.name, style = MaterialTheme.typography.labelMedium)
            if (member.isHost) {
                Text(
                    "房主",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MessageList(
    messages: List<ChatMessage>,
    transfers: Map<String, TransferProgress>,
    receipts: Map<String, Set<String>>,
    onOpenFile: (FileRef) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // 首帧就在列表里的都是历史记录：它们不该一条条飞进来，否则打开就是动画雨
    val initialIds = remember { messages.mapTo(HashSet()) { it.id.value } }

    var landedOnce by remember { mutableStateOf(false) }
    var seenCount by remember { mutableIntStateOf(messages.size) }

    // 贴着底部才算「跟读」；手滑上去以后不再强行把用户拽回来
    val nearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
            last.index >= info.totalItemsCount - BOTTOM_SLACK
        }
    }

    LaunchedEffect(messages.size, nearBottom) {
        if (nearBottom) seenCount = messages.size
    }
    val unseen = (messages.size - seenCount).coerceAtLeast(0)

    LaunchedEffect(messages.size, messages.lastOrNull()?.id) {
        if (messages.isEmpty()) return@LaunchedEffect
        if (!landedOnce) {
            // 首次进房直接落到底部：滚过几百条历史纯属浪费时间
            landedOnce = true
            listState.scrollToItem(messages.lastIndex)
        } else if (nearBottom) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val bubbleMax: Dp = maxWidth * BUBBLE_WIDTH_FRACTION
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            itemsIndexed(messages, key = { _, message -> message.id.value }) { index, message ->
                val fresh = message.id.value !in initialIds
                Column(
                    // 插入新消息时旧条目平滑让位；淡入自己做，这里只留位移
                    modifier = Modifier.animateItem(
                        fadeInSpec = null,
                        fadeOutSpec = tween(Motion.Fast),
                        placementSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow),
                    ),
                ) {
                    // 相邻消息超过 5 分钟才插一条时间，不然每行都挂个钟表没意义
                    if (shouldShowTime(messages.getOrNull(index - 1), message)) {
                        TimePill(message.wallAt)
                    }
                    BubbleIn(fresh = fresh, mine = message.mine) {
                        when {
                            message.kind == MessageKind.SYSTEM -> SystemRow(message.text)
                            message.kind == MessageKind.FILE -> {
                                // 不同模块里的 public 属性不能智能转换，先取到局部变量
                                val file = message.file
                                if (file != null) {
                                    FileMessage(
                                        file = file,
                                        progress = transfers[file.id],
                                        mine = message.mine,
                                        bubbleMax = bubbleMax,
                                        onOpenFile = onOpenFile,
                                    )
                                }
                            }
                            else -> TextMessage(
                                message = message,
                                bubbleMax = bubbleMax,
                                deliveredBy = receipts[message.id.value]?.size ?: 0,
                            )
                        }
                    }
                }
            }
        }

        // 用户正在翻旧消息时不打扰，只在角上提示；点了才动
        AnimatedVisibility(
            visible = messages.isNotEmpty() && !nearBottom,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 14.dp),
            enter = fadeIn(tween(Motion.Fast)) +
                slideInVertically(spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow)) { it / 2 } +
                scaleIn(Motion.Gentle, initialScale = 0.85f),
            exit = fadeOut(tween(Motion.Fast)) + scaleOut(tween(Motion.Fast), targetScale = 0.85f),
        ) {
            Surface(
                onClick = {
                    scope.launch { listState.animateScrollToItem(messages.lastIndex) }
                },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                shadowElevation = 3.dp,
            ) {
                Text(
                    if (unseen > 0) "↓ $unseen 条新消息" else "↓ 回到底部",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/**
 * 新消息的入场：从自己那一侧推出来，并从底部微微放大。
 *
 * 不用 AnimatedVisibility：它首帧高度为零，会把「滚到底部」和列表测量都带偏。
 * 只改绘制层（alpha / 位移 / 缩放），布局高度从第一帧就是最终值。
 * 历史消息直接落在原位（[fresh] 为 false），否则每次进房都是一屏乱飞。
 */
@Composable
private fun BubbleIn(fresh: Boolean, mine: Boolean, content: @Composable () -> Unit) {
    val appear = remember { Animatable(if (fresh) 0f else 1f) }
    LaunchedEffect(appear) {
        if (fresh) {
            appear.animateTo(1f, animationSpec = Motion.Gentle)
        }
    }
    val side = with(LocalDensity.current) { 26.dp.toPx() }
    val p = appear.value.coerceIn(0f, 1f)
    Box(
        modifier = Modifier.graphicsLayer {
            alpha = p
            translationX = (1f - p) * (if (mine) side else -side)
            transformOrigin = TransformOrigin(if (mine) 1f else 0f, 1f)
            val s = 0.92f + 0.08f * p
            scaleX = s
            scaleY = s
        },
    ) { content() }
}

@Composable
private fun TimePill(wallAt: Long) {
    val text = remember(wallAt) { formatTime(wallAt) }
    if (text.isEmpty()) return
    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 相邻消息超过这么久才显示时间。 */
private const val TIME_GROUP_GAP_MS = 5 * 60 * 1000L

private fun shouldShowTime(previous: ChatMessage?, message: ChatMessage): Boolean {
    if (message.wallAt <= 0L) return false
    if (previous == null || previous.wallAt <= 0L) return true
    return message.wallAt - previous.wallAt > TIME_GROUP_GAP_MS
}

private fun formatTime(wallAt: Long): String {
    if (wallAt <= 0L) return ""
    val moment = java.util.Calendar.getInstance().apply { timeInMillis = wallAt }
    val today = java.util.Calendar.getInstance()
    val sameDay = moment.get(java.util.Calendar.YEAR) == today.get(java.util.Calendar.YEAR) &&
        moment.get(java.util.Calendar.DAY_OF_YEAR) == today.get(java.util.Calendar.DAY_OF_YEAR)
    val pattern = if (sameDay) "HH:mm" else "MM-dd HH:mm"
    return java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault()).format(moment.time)
}

@Composable
private fun SystemRow(text: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Text(
                text,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun TextMessage(message: ChatMessage, bubbleMax: Dp, deliveredBy: Int) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.mine) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            horizontalAlignment = if (message.mine) Alignment.End else Alignment.Start,
            modifier = Modifier.widthIn(max = bubbleMax),
        ) {
            if (!message.mine) {
                Text(
                    message.sender,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 10.dp, bottom = 3.dp),
                )
            }
            Surface(
                shape = bubbleShape(mine = message.mine),
                color = if (message.mine) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surface,
            ) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (message.mine) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                )
            }
            // 送达回执只显示在「我发的」消息下；没人确认时什么都不写，不占位
            AnimatedVisibility(
                visible = message.mine && deliveredBy > 0,
                enter = fadeIn(tween(Motion.Fast)) + expandVertically(tween(Motion.Fast)),
                exit = fadeOut(tween(Motion.Fast)) + shrinkVertically(tween(Motion.Fast)),
            ) {
                AnimatedContent(
                    targetState = deliveredBy,
                    transitionSpec = {
                        // 人数只会往上走，所以新数字从下方进来、旧数字向上走
                        (fadeIn(tween(Motion.Fast)) + slideInVertically { it / 2 })
                            .togetherWith(fadeOut(tween(Motion.Fast)) + slideOutVertically { -it / 2 })
                    },
                    label = "receipt",
                ) { count ->
                    Text(
                        if (count == 1) "已送达" else "已送达 $count 人",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 3.dp, end = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun FileMessage(
    file: FileRef,
    progress: TransferProgress?,
    mine: Boolean,
    bubbleMax: Dp,
    onOpenFile: (FileRef) -> Unit,
) {
    val running = progress == null || progress.status == TransferStatus.RUNNING
    val failed = progress?.status == TransferStatus.FAILED
    val canOpen = !running && !failed && file.path != null

    // 进度按片到达，直接赋给进度条会一格一格跳；补间让它像水柱一样涨
    val fraction by animateFloatAsState(
        targetValue = progress?.fraction ?: 0f,
        animationSpec = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow),
        label = "progress",
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            shape = bubbleShape(mine = mine),
            color = if (mine) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surface,
            modifier = Modifier.widthIn(min = 210.dp, max = bubbleMax),
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FileBadge(file.name, mine)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        file.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        fileStatus(progress, file, mine),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (failed) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    AnimatedVisibility(
                        visible = running && progress != null,
                        enter = fadeIn(tween(Motion.Base)) + expandVertically(tween(Motion.Base)),
                        exit = fadeOut(tween(Motion.Base)) + shrinkVertically(tween(Motion.Base)),
                    ) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                AnimatedVisibility(
                    visible = canOpen,
                    enter = fadeIn(tween(Motion.Base)) + scaleIn(Motion.Gentle, initialScale = 0.8f),
                    exit = fadeOut(tween(Motion.Fast)),
                ) {
                    TextButton(onClick = { onOpenFile(file) }) { Text("打开") }
                }
            }
        }
    }
}

private fun fileStatus(progress: TransferProgress?, file: FileRef, mine: Boolean): String = when {
    progress == null -> if (mine) "等待对方接收…" else "准备接收…"
    progress.status == TransferStatus.FAILED -> "传输失败"
    progress.status == TransferStatus.DONE ->
        (if (mine) "已发送 · " else "已接收 · ") + formatSize(file.sizeBytes)
    else -> {
        val percent = (progress.fraction * 100).toInt()
        "$percent% · ${formatSize(progress.doneBytes)} / ${formatSize(progress.totalBytes)}"
    }
}

@Composable
private fun FileBadge(name: String, mine: Boolean) {
    val extension = name.substringAfterLast('.', "").take(4).uppercase()
    Box(
        modifier = Modifier
            .size(38.dp)
            .background(
                color = if (mine) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = extension.ifBlank { "文件" },
            style = MaterialTheme.typography.labelSmall,
            color = if (mine) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun bubbleShape(mine: Boolean) = if (mine) {
    RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 4.dp, bottomStart = 16.dp)
} else {
    RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 16.dp, bottomStart = 4.dp)
}

@Composable
private fun Composer(onSendText: (String) -> Unit, onSendFile: (android.net.Uri) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onSendFile(uri)
    }
    val fileInteraction = remember { MutableInteractionSource() }
    val sendInteraction = remember { MutableInteractionSource() }

    Column {
        HorizontalDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { filePicker.launch(arrayOf("*/*")) },
                interactionSource = fileInteraction,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.pressScale(fileInteraction),
            ) { Text("文件") }
            OutlinedTextField(
                value = input,
                onValueChange = { if (it.length <= 8000) input = it },
                placeholder = { Text("说点什么") },
                modifier = Modifier.weight(1f),
                maxLines = 4,
                shape = RoundedCornerShape(18.dp),
            )
            Button(
                onClick = {
                    onSendText(input)
                    input = ""
                },
                enabled = input.isNotBlank(),
                interactionSource = sendInteraction,
                modifier = Modifier.pressScale(sendInteraction),
            ) { Text("发送") }
        }
    }
}

@Composable
private fun DisconnectedBar(reconnecting: Boolean, onLeave: () -> Unit) {
    Column {
        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // 重连时呼吸灯表明「还在动」，不是卡死了
                StatusDot(
                    color = if (reconnecting) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error,
                    pulsing = reconnecting,
                )
                AnimatedContent(
                    targetState = reconnecting,
                    transitionSpec = {
                        (fadeIn(tween(Motion.Fast)) + slideInVertically { it / 3 })
                            .togetherWith(fadeOut(tween(Motion.Fast)) + slideOutVertically { -it / 3 })
                    },
                    label = "connState",
                ) { isReconnecting ->
                    Text(
                        if (isReconnecting) "正在重连…" else "连接已断开",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TextButton(onClick = onLeave) { Text(if (reconnecting) "取消" else "返回连接页") }
        }
    }
}

/** 小圆点：静止时是不带情绪的实心点，重连时才呼吸。 */
@Composable
private fun StatusDot(color: Color, pulsing: Boolean) {
    val alpha = if (pulsing) pulseAlpha() else 1f
    Box(
        modifier = Modifier
            .size(8.dp)
            .alpha(alpha)
            .background(color, CircleShape),
    )
}

@Composable
private fun pulseAlpha(): Float {
    val transition = rememberInfiniteTransition(label = "pulse")
    val alpha by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = Motion.Emphasized),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulseAlpha",
    )
    return alpha
}
