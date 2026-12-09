package com.lans.chat.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lans.chat.core.transport.ChatMessage
import com.lans.chat.core.transport.FileRef
import com.lans.chat.core.transport.MessageKind
import com.lans.chat.core.transport.TransferProgress
import com.lans.chat.core.transport.TransferStatus
import com.lans.chat.core.transport.formatSize

/** 气泡最多占消息区宽度的这么多：横屏与平板上不再是一根竖条。 */
private const val BUBBLE_WIDTH_FRACTION = 0.78f

/**
 * 根页面：连接页与聊天页二选一，靠状态驱动，不引入导航库。
 *
 * 两个页面之间用淡入淡出过渡而不是滑屏：这是「同一个应用的状态变了」，
 * 不是「进入了下一层」。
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

    Scaffold(
        topBar = { AppTopBar(state = state, onLeave = viewModel::leave) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Crossfade(
            targetState = state.inChat,
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            label = "root",
        ) { inChat ->
            if (inChat) {
                ConversationScreen(
                    state = state,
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
                Text(
                    state.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        actions = {
            if (state.inChat) {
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
        if (state.usingDefaultPassphrase) {
            DefaultPassphraseStrip()
        }
        if (state.members.isNotEmpty()) {
            MemberStrip(state.members)
        }
        MessageList(
            messages = state.messages,
            transfers = state.transfers,
            receipts = state.receipts,
            onOpenFile = onOpenFile,
            modifier = Modifier.weight(1f),
        )
        if (state.connected) {
            Composer(onSendText = onSendText, onSendFile = onSendFile)
        } else {
            DisconnectedBar(reconnecting = state.reconnecting, onLeave = onLeave)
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
            items(members, key = { it.id }) { member -> MemberChip(member) }
        }
    }
}

@Composable
private fun MemberChip(member: MemberUi) {
    Surface(
        shape = CircleShape,
        color = if (member.isSelf) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceVariant,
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

    // 只有新消息才滚动，避免同一批消息里重复触发动画
    LaunchedEffect(messages.size, messages.lastOrNull()?.id) {
        if (messages.isNotEmpty()) {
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
                Column {
                    // 相邻消息超过 5 分钟才插一条时间，不然每行都挂个钟表没意义
                    if (shouldShowTime(messages.getOrNull(index - 1), message)) {
                        TimePill(message.wallAt)
                    }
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
            if (message.mine && deliveredBy > 0) {
                Text(
                    if (deliveredBy == 1) "已送达" else "已送达 $deliveredBy 人",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 3.dp, end = 6.dp),
                )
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
                    if (running && progress != null) {
                        LinearProgressIndicator(
                            progress = { progress.fraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                if (canOpen) {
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
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) { Text("文件") }
            OutlinedTextField(
                value = input,
                onValueChange = { if (it.length <= 8000) input = it },
                placeholder = { Text("说点什么") },
                modifier = Modifier.weight(1f),
                maxLines = 4,
            )
            Button(
                onClick = {
                    onSendText(input)
                    input = ""
                },
                enabled = input.isNotBlank(),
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
            Text(
                if (reconnecting) "正在重连…" else "连接已断开",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onLeave) { Text(if (reconnecting) "取消" else "返回连接页") }
        }
    }
}
