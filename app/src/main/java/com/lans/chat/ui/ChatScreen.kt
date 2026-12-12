package com.lans.chat.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lans.chat.core.transport.ChatMessage
import com.lans.chat.core.transport.FileRef
import com.lans.chat.core.transport.MessageKind
import com.lans.chat.core.transport.TransferProgress
import com.lans.chat.core.transport.TransferStatus
import com.lans.chat.core.transport.formatSize
import com.lans.chat.ui.motion.Motion
import com.lans.chat.ui.term.TermCorner
import com.lans.chat.ui.term.TermGhostButton
import com.lans.chat.ui.term.TermProgress
import com.lans.chat.ui.term.TermTone
import kotlinx.coroutines.launch

/** 判定「贴着底部」的容差。 */
private const val BOTTOM_SLACK = 2

/** 时间戳列宽：等宽字体下固定宽度才能对齐。 */
private val StampWidth = 38.dp

/**
 * 根页面：连接页与聊天页二选一，靠状态驱动，不引入导航库。
 */
@Composable
fun ChatScreen(viewModel: ChatViewModel) {
    val state by viewModel.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostStateHolder() }

    LaunchedEffect(state.error) {
        state.error?.let {
            snackbarHostState.show(it, error = true)
            viewModel.clearError()
        }
    }
    LaunchedEffect(state.notice) {
        state.notice?.let {
            snackbarHostState.show(it, error = false)
            viewModel.clearNotice()
        }
    }

    BackHandler(enabled = state.inChat) { viewModel.leave() }

    // 退出动画还在跑时 state 已清空，留快照避免聊天页淡出时变空白
    var lastChatState by remember { mutableStateOf(state) }
    SideEffect { if (state.inChat) lastChatState = state }
    val chatState = if (state.inChat) state else lastChatState

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // 横向：横屏时刘海/挖孔在左右侧
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            // 底部：systemBars 与 ime 取并集。键盘弹起时 ime 更高，
            // 关闭时回落到手势条高度，两者不会相加
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
    ) {
        // 状态栏区域单独做一条窗框：既避开系统图标，又让它和会话抬头能分开
        StatusBand()
        TermHeader(state = state, onLeave = viewModel::leave)
        AnimatedContent(
            targetState = state.inChat,
            modifier = Modifier.weight(1f),
            transitionSpec = {
                if (targetState) {
                    (slideInVertically(
                        animationSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow),
                        initialOffsetY = { it / 18 },
                    ) + fadeIn(tween(Motion.Base, easing = Motion.Decelerate)))
                        .togetherWith(fadeOut(tween(Motion.Fast, easing = Motion.Accelerate)))
                } else {
                    fadeIn(tween(Motion.Base, easing = Motion.Decelerate))
                        .togetherWith(
                            fadeOut(tween(Motion.Fast, easing = Motion.Accelerate)) +
                                slideOutVertically(tween(Motion.Slow, easing = Motion.Accelerate)) { it / 22 },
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
                    localIp = state.localIp,
                    rooms = state.rooms,
                    onHost = viewModel::startHost,
                    onJoin = viewModel::joinRoom,
                    onScan = viewModel::scanRooms,
                    onRequestKeepAlive = viewModel::requestIgnoreBatteryOptimizations,
                )
            }
        }
        // 提示不再用 Snackbar（那个黑条在这套配色里像异物），改为底部一行绿字
        TermToast(holder = snackbarHostState)
    }
}

/**
 * 状态栏区域：一条比正文更深的底 + 下边框。
 *
 * 高度取真实的 statusBars inset，不是写死的 dp——刘海、挖孔、
 * 不同 OEM 的状态栏高度都不一样，写死一定在某台机器上重叠。
 */
@Composable
private fun StatusBand() {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
        Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
        Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outline))
    }
}

/**
 * 底部的状态行。Snackbar 的圆角深色胶囊在终端配色里很跳，
 * 所以换成一行带 `!` / `#` 前缀的文本，3 秒后自己消失。
 */
private class SnackbarHostStateHolder {
    private val _message = mutableStateOf<Pair<String, Boolean>?>(null)
    val message: Pair<String, Boolean>? get() = _message.value

    suspend fun show(text: String, error: Boolean) {
        _message.value = text to error
        kotlinx.coroutines.delay(3000)
        if (_message.value?.first == text) _message.value = null
    }
}

@Composable
private fun TermToast(holder: SnackbarHostStateHolder) {
    AnimatedVisibility(
        visible = holder.message != null,
        enter = fadeIn(tween(Motion.Fast)) + expandVertically(tween(Motion.Base)),
        exit = fadeOut(tween(Motion.Fast)) + shrinkVertically(tween(Motion.Fast)),
    ) {
        val payload = holder.message
        if (payload != null) {
            val (text, error) = payload
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    if (error) "!" else "#",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
                Text(
                    text,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/**
 * 顶栏：一行会话抬头，等价于终端窗口的标题栏。
 *
 * 不用 TopAppBar：它强制 64dp 高度和 Material 的 title/actions 布局。
 */
@Composable
private fun TermHeader(state: ChatUiState, onLeave: () -> Unit) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 10.dp, top = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = state.headerTitle,
                    transitionSpec = {
                        (fadeIn(tween(Motion.Fast)) + slideInVertically { it / 2 })
                            .togetherWith(fadeOut(tween(Motion.Fast)) + slideOutVertically { -it / 2 })
                    },
                    label = "title",
                ) { title ->
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // 状态灯：连上时是实心绿块，断开时是空心灰块，闪烁只在重连时出现
                    val lamp = if (state.inChat && !state.connected) {
                        if (state.reconnecting) MaterialTheme.colorScheme.secondary
                        else MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                    Box(Modifier.width(5.dp).height(5.dp).background(lamp))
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
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            AnimatedVisibility(visible = state.inChat) {
                TermGhostButton(label = "[leave]", onClick = onLeave)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outline))
    }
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
        AnimatedVisibility(
            visible = state.usingDefaultPassphrase,
            enter = expandVertically(spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)) + fadeIn(tween(Motion.Base)),
            exit = shrinkVertically(tween(Motion.Base)) + fadeOut(tween(Motion.Fast)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 16.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("!", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                Text(
                    "未设口令，同网段任何设备都能加入",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        MemberLine(state.members)

        MessageLog(
            messages = state.messages,
            transfers = state.transfers,
            receipts = state.receipts,
            onOpenFile = onOpenFile,
            modifier = Modifier.weight(1f),
        )

        AnimatedContent(
            targetState = state.connected,
            transitionSpec = {
                val enter = spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)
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
                PromptComposer(onSendText = onSendText, onSendFile = onSendFile)
            } else {
                OfflineLine(reconnecting = state.reconnecting, onLeave = onLeave)
            }
        }
    }
}

/** 成员不再是胶囊，而是一行 `# 4 peers: 我(host) 小红`。 */
@Composable
private fun MemberLine(members: List<MemberUi>) {
    AnimatedVisibility(
        visible = members.isNotEmpty(),
        enter = expandVertically(spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)) + fadeIn(tween(Motion.Base)),
        exit = shrinkVertically(tween(Motion.Base)) + fadeOut(tween(Motion.Fast)),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "# ${members.size} peers  ",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    members.joinToString("  ") { m ->
                        buildString {
                            append(m.name)
                            if (m.isHost) append("(host)")
                            if (m.isSelf) append("*")
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)))
        }
    }
}

@Composable
private fun MessageLog(
    messages: List<ChatMessage>,
    transfers: Map<String, TransferProgress>,
    receipts: Map<String, Set<String>>,
    onOpenFile: (FileRef) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val initialIds = remember { messages.mapTo(HashSet()) { it.id.value } }

    var landedOnce by remember { mutableStateOf(false) }
    var seenCount by remember { mutableIntStateOf(messages.size) }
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
            landedOnce = true
            listState.scrollToItem(messages.lastIndex)
        } else if (nearBottom) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Box(modifier.fillMaxWidth()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp, Alignment.Bottom),
        ) {
            itemsIndexed(messages, key = { _, m -> m.id.value }) { index, message ->
                val fresh = message.id.value !in initialIds
                Column(
                    modifier = Modifier.animateItem(
                        fadeInSpec = null,
                        fadeOutSpec = tween(Motion.Fast),
                        placementSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow),
                    ),
                ) {
                    if (shouldShowStamp(messages.getOrNull(index - 1), message)) {
                        StampLine(message.wallAt)
                    }
                    LogIn(fresh = fresh) {
                        when {
                            message.kind == MessageKind.SYSTEM -> SystemLine(message.text)
                            message.kind == MessageKind.FILE -> {
                                val file = message.file
                                if (file != null) {
                                    FileLine(
                                        file = file,
                                        progress = transfers[file.id],
                                        mine = message.mine,
                                        onOpenFile = onOpenFile,
                                    )
                                }
                            }
                            else -> TextLine(
                                message = message,
                                deliveredBy = receipts[message.id.value]?.size ?: 0,
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = messages.isNotEmpty() && !nearBottom,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 10.dp),
            enter = fadeIn(tween(Motion.Fast)) + scaleIn(Motion.Gentle, initialScale = 0.85f),
            exit = fadeOut(tween(Motion.Fast)),
        ) {
            val interaction = remember { MutableInteractionSource() }
            Box(
                modifier = Modifier
                    .clickable(interactionSource = interaction, indication = null) {
                        scope.launch { listState.animateScrollToItem(messages.lastIndex) }
                    }
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    if (unseen > 0) "[↓ $unseen new]" else "[↓ end]",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

/** 新行入场：只改绘制层，不占首帧布局高度。 */
@Composable
private fun LogIn(fresh: Boolean, content: @Composable () -> Unit) {
    val appear = remember { Animatable(if (fresh) 0f else 1f) }
    LaunchedEffect(appear) {
        if (fresh) appear.animateTo(1f, animationSpec = Motion.Gentle)
    }
    val p = appear.value.coerceIn(0f, 1f)
    Box(
        Modifier.graphicsLayer {
            alpha = p
            translationY = (1f - p) * 8f
        },
    ) { content() }
}

/** 时间分隔：`-- 14:02 --`，终端里最常见的时间标注形式。 */
@Composable
private fun StampLine(wallAt: Long) {
    val text = remember(wallAt) { formatStamp(wallAt) }
    if (text.isEmpty()) return
    Text(
        "-- $text --",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
    )
}

private const val TIME_GROUP_GAP_MS = 5 * 60 * 1000L

private fun shouldShowStamp(previous: ChatMessage?, message: ChatMessage): Boolean {
    if (message.wallAt <= 0L) return false
    if (previous == null || previous.wallAt <= 0L) return true
    return message.wallAt - previous.wallAt > TIME_GROUP_GAP_MS
}

private fun formatStamp(wallAt: Long): String {
    if (wallAt <= 0L) return ""
    val moment = java.util.Calendar.getInstance().apply { timeInMillis = wallAt }
    val today = java.util.Calendar.getInstance()
    val sameDay = moment.get(java.util.Calendar.YEAR) == today.get(java.util.Calendar.YEAR) &&
        moment.get(java.util.Calendar.DAY_OF_YEAR) == today.get(java.util.Calendar.DAY_OF_YEAR)
    val pattern = if (sameDay) "HH:mm" else "MM-dd HH:mm"
    return java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault()).format(moment.time)
}

/** 系统消息：`## 小红 加入了`，居中的独立一行。 */
@Composable
private fun SystemLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    )
}

/**
 * 文本消息：一条日志行。
 *
 * ```
 * 14:02 我     稍等，正在压缩
 * 14:03 小红   好，不急。
 * ```
 *
 * 自己的消息用绿色名字 + 左侧 2dp 绿条标出，
 * 不做气泡：气泡在这套界面里会立刻退回「聊天 App」，日志行才像终端。
 */
@Composable
private fun TextLine(message: ChatMessage, deliveredBy: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (message.mine) {
                    Modifier
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.05f))
                        .padding(start = 6.dp)
                } else Modifier
            ),
        verticalAlignment = Alignment.Top,
    ) {
        if (message.mine) {
            Box(
                Modifier
                    .width(2.dp)
                    .height(BarHeight)
                    .background(MaterialTheme.colorScheme.primary),
            )
            Text(" ", style = MaterialTheme.typography.bodySmall)
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    if (message.wallAt > 0) remember(message.wallAt) { formatStamp(message.wallAt) } else "--:--",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.width(StampWidth),
                )
                Text(
                    message.sender,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (message.mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(NameWidth),
                )
                Text(
                    message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
            if (message.mine && deliveredBy > 0) {
                Text(
                    if (deliveredBy == 1) "  └ 已送达" else "  └ 已送达 $deliveredBy 人",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    modifier = Modifier.padding(start = StampWidth),
                )
            }
        }
    }
}

/** 名字列宽：让消息正文左边对齐。 */
private val NameWidth = 62.dp

/** 自己那侧竖条的高度：约等于一行正文。 */
private val BarHeight = 20.dp

/**
 * 文件消息：终端里的一行文件块。
 *
 * ```
 * 14:05 小红   [FILE] 周报.zip 4.2MB
 *              ███████░░░  62%  2.6MB/s
 * ```
 */
@Composable
private fun FileLine(
    file: FileRef,
    progress: TransferProgress?,
    mine: Boolean,
    onOpenFile: (FileRef) -> Unit,
) {
    val running = progress == null || progress.status == TransferStatus.RUNNING
    val failed = progress?.status == TransferStatus.FAILED
    val canOpen = !running && !failed && file.path != null
    val fraction by androidx.compose.animation.core.animateFloatAsState(
        targetValue = progress?.fraction ?: 0f,
        animationSpec = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow),
        label = "progress",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (mine) Modifier
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.05f))
                    .padding(start = 6.dp)
                else Modifier
            ),
        verticalAlignment = Alignment.Top,
    ) {
        if (mine) {
            Box(Modifier.width(2.dp).height(if (running) 42.dp else 20.dp).background(MaterialTheme.colorScheme.primary))
            Text(" ", style = MaterialTheme.typography.bodySmall)
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (file.path != null && !mine) "[RECV]" else "[FILE]",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                )
                Text(
                    " ${file.name}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    " ${formatSize(file.sizeBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (running && progress != null) {
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TermProgress(
                        fraction = fraction,
                        modifier = Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        "${(progress.fraction * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(34.dp),
                        textAlign = TextAlign.End,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.padding(top = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        when {
                            failed -> "! 传输失败"
                            progress?.status == TransferStatus.DONE -> if (mine) "# 已发送" else "# 已接收"
                            else -> "# 等待接收"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (canOpen) {
                        Text(
                            "[打开]",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { onOpenFile(file) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 输入区就是一行提示符：`>` 后跟光标。
 *
 * 没有输入框边框、没有「发送」按钮——终端里回车即发送。
 * 但仍保留一个可点的 `[发送]`，因为手机上的回车常被输入法占用。
 */
@Composable
private fun PromptComposer(onSendText: (String) -> Unit, onSendFile: (android.net.Uri) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onSendFile(uri)
    }

    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outline))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                ">",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            BasicTextField(
                value = input,
                onValueChange = { if (it.length <= 8000) input = it },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    imeAction = androidx.compose.ui.text.input.ImeAction.Send,
                ),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                    onSend = {
                        if (input.isNotBlank()) {
                            onSendText(input)
                            input = ""
                        }
                    },
                ),
                maxLines = 4,
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    Box {
                        if (input.isEmpty()) {
                            Text(
                                "说点什么",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                            )
                        }
                        inner()
                    }
                },
            )
            TermGhostButton(label = "[file]", onClick = { filePicker.launch(arrayOf("*/*")) })
            Text(
                "[send]",
                style = MaterialTheme.typography.labelMedium,
                color = if (input.isNotBlank()) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = input.isNotBlank(),
                    ) {
                        onSendText(input)
                        input = ""
                    }
                    .padding(horizontal = 2.dp, vertical = 6.dp),
            )
        }
    }
}

/** 断开/重连：一行状态，带闪烁的方块光标表示「还在动」。 */
@Composable
private fun OfflineLine(reconnecting: Boolean, onLeave: () -> Unit) {
    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outline))
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                if (reconnecting) "!" else "x",
                style = MaterialTheme.typography.labelLarge,
                color = if (reconnecting) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
            )
            AnimatedContent(
                targetState = reconnecting,
                transitionSpec = {
                    (fadeIn(tween(Motion.Fast)) + slideInVertically { it / 3 })
                        .togetherWith(fadeOut(tween(Motion.Fast)) + slideOutVertically { -it / 3 })
                },
                label = "connState",
            ) { retrying ->
                Text(
                    if (retrying) "正在重连，退避 1/2/4/8/16 秒" else "连接已断开",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Box(Modifier.weight(1f))
            TermGhostButton(label = if (reconnecting) "取消" else "返回", onClick = onLeave)
        }
    }
}