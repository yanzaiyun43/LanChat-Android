package com.lans.chat.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import com.lans.chat.core.transport.ChatMessage

@OptIn(ExperimentalMaterial3Api::class)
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("局域网聊天", style = MaterialTheme.typography.titleMedium)
                        val subtitle = when (state.mode) {
                            ChatMode.IDLE -> "未连接"
                            ChatMode.HOSTING -> "房主 · ${state.localIp}:${state.port} · ${state.peers.size} 人在线"
                            ChatMode.JOINED -> "已加入 · ${state.peers.size} 人在线"
                        }
                        Text(subtitle, style = MaterialTheme.typography.bodySmall)
                    }
                },
                actions = {
                    if (state.mode != ChatMode.IDLE) {
                        TextButton(onClick = viewModel::leave) { Text("断开") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().padding(innerPadding)) {
            if (state.mode == ChatMode.IDLE) {
                ConnectionPanel(
                    defaultNickname = "用户${(100..999).random()}",
                    busy = state.busy,
                    onHost = viewModel::startHost,
                    onJoin = viewModel::joinRoom,
                )
            } else {
                ChatBody(
                    messages = state.messages,
                    usingDefaultPassphrase = state.usingDefaultPassphrase,
                    onSendText = viewModel::sendText,
                    onSendFile = viewModel::sendFile,
                )
            }
        }
    }
}

@Composable
private fun ConnectionPanel(
    defaultNickname: String,
    busy: Boolean,
    onHost: (String, String) -> Unit,
    onJoin: (String, String, String) -> Unit,
) {
    var nickname by rememberSaveable { mutableStateOf(defaultNickname) }
    var passphrase by rememberSaveable { mutableStateOf("") }
    var hostIp by rememberSaveable { mutableStateOf("") }
    var maxPeers by rememberSaveable { mutableStateOf("4") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("连接", style = MaterialTheme.typography.titleLarge)
        Text(
            "双方填写相同口令才能互通；口令同时决定房间，不需要记房间号。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        OutlinedTextField(
            value = nickname,
            onValueChange = { nickname = it },
            label = { Text("昵称") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = passphrase,
            onValueChange = { passphrase = it },
            label = { Text("加密口令（留空则用内置口令，任何同网段设备可加入）") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )

        HorizontalDivider()

        Text("开一个房间", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = maxPeers,
            onValueChange = { input -> maxPeers = input.filter { it.isDigit() }.take(2) },
            label = { Text("最多几人") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = { onHost(nickname, passphrase) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "处理中…" else "开启房间") }

        HorizontalDivider()

        Text("加入别人的房间", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = hostIp,
            onValueChange = { hostIp = it },
            label = { Text("房主 IP（对方界面顶部显示）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(
            onClick = { onJoin(hostIp, nickname, passphrase) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "连接中…" else "连接") }
    }
}

@Composable
private fun ChatBody(
    messages: List<ChatMessage>,
    usingDefaultPassphrase: Boolean,
    onSendText: (String) -> Unit,
    onSendFile: (android.net.Uri) -> Unit,
) {
    val listState = rememberLazyListState()
    var input by rememberSaveable { mutableStateOf("") }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onSendFile(uri)
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        if (usingDefaultPassphrase) {
            Text(
                "未设口令：同网段任何设备都能加入",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(messages, key = { it.id.value }) { message ->
                MessageRow(message)
            }
        }

        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text("说点什么") },
                modifier = Modifier.weight(1f),
                maxLines = 3,
            )
            Button(
                onClick = {
                    onSendText(input)
                    input = ""
                },
                enabled = input.isNotBlank(),
            ) { Text("发送") }
            OutlinedButton(onClick = { filePicker.launch(arrayOf("*/*")) }) { Text("文件") }
        }
        Text(
            text = "接收到的文件保存在应用目录 received/ 下",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun MessageRow(message: ChatMessage) {
    val isMine = message.mine
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            horizontalAlignment = if (isMine) Alignment.End else Alignment.Start,
            modifier = Modifier
                .widthIn(max = 300.dp)
                .background(
                    color = if (isMine) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (!isMine) {
                Text(
                    message.sender,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                )
            }
            Text(message.text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
