package com.lans.chat.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import com.lans.chat.ChatForegroundService
import com.lans.chat.core.application.MessageTimeline
import com.lans.chat.core.domain.Nickname
import com.lans.chat.core.domain.Outcome
import com.lans.chat.core.domain.Room
import com.lans.chat.core.domain.RoomState
import com.lans.chat.core.domain.SystemMonotonicClock
import com.lans.chat.core.security.RoomKey
import com.lans.chat.core.transport.ChatMessage
import com.lans.chat.core.transport.DEFAULT_PASSPHRASE
import com.lans.chat.core.transport.GuestSession
import com.lans.chat.core.transport.HostSession
import com.lans.chat.core.transport.PeerInfo
import com.lans.chat.core.transport.SessionState
import com.lans.chat.core.transport.TransferProgress
import com.lans.chat.core.transport.roomIdFromPassphrase
import com.lans.chat.core.transport.wireBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 界面与领域之间的唯一通道：只暴露 [ChatUiState]，不泄漏任何领域对象。
 */
class ChatViewModel(application: Application) : AndroidViewModel(application) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val timeline = MessageTimeline()

    private var host: HostSession? = null
    private var guest: GuestSession? = null
    private var collectors: Job? = null

    private val _state = MutableStateFlow(
        ChatUiState(localIp = localIpv4())
    )
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    private val receiveDir: File
        get() = (getApplication<Application>().getExternalFilesDir("received")
            ?: File(getApplication<Application>().filesDir, "received"))
            .apply { if (!exists()) mkdirs() }

    // ---------------- 会话控制 ----------------

    fun startHost(nicknameInput: String, passphraseInput: String, maxPeers: Int = 4) {
        val nickname = Nickname.ofOrNull(nicknameInput) ?: run {
            fail("昵称不能为空且不超过 24 字"); return
        }
        if (host != null || guest != null) return

        _state.value = _state.value.copy(
            busy = true,
            error = null,
            messages = emptyList(),
            transfers = emptyMap(),
            usingDefaultPassphrase = false,
        )
        scope.launch {
            try {
                val (passphrase, usingDefault) = effectivePassphrase(passphraseInput)
                val roomId = roomIdFromPassphrase(passphrase)
                val key = withContext(Dispatchers.Default) {
                    RoomKey.derive(passphrase.toCharArray(), roomId.wireBytes())
                }
                val roomOutcome = Room.openAsHost(
                    roomId,
                    nickname,
                    maxPeers,
                    sessionKeyId = roomId.value,
                    now = 0,
                )
                val room = when (roomOutcome) {
                    is Outcome.Ok -> roomOutcome.value
                    is Outcome.Rejected -> {
                        fail("开启房间失败：${roomOutcome.reason}")
                        return@launch
                    }
                }

                val session = withContext(Dispatchers.IO) {
                    HostSession(
                        port = DEFAULT_PORT,
                        room = room,
                        key = key,
                        nickname = nickname,
                        timeline = timeline,
                        receiveDir = receiveDir,
                        scope = scope,
                    ).start()
                }
                host = session
                startKeepAlive("房间已开启 · 端口 ${session.boundPort}")
                _state.value = _state.value.copy(
                    mode = ChatMode.HOSTING,
                    connected = true,
                    busy = false,
                    port = session.boundPort,
                    localIp = localIpv4(),
                    selfName = nickname.value,
                    maxPeers = maxPeers,
                    usingDefaultPassphrase = usingDefault,
                    notice = "房间已开启，把本机地址和口令告诉对方",
                )
                observe(session.messages, session.peers, session.transfers, session.notices, session.state)
            } catch (e: Exception) {
                fail("开启房间失败：${e.message}")
            }
        }
    }

    fun joinRoom(ip: String, nicknameInput: String, passphraseInput: String) {
        val nickname = Nickname.ofOrNull(nicknameInput) ?: run {
            fail("昵称不能为空且不超过 24 字"); return
        }
        if (host != null || guest != null) return
        if (ip.isBlank()) {
            fail("请输入房主 IP"); return
        }

        _state.value = _state.value.copy(busy = true, error = null, connected = false, messages = emptyList(), transfers = emptyMap())
        scope.launch {
            try {
                val (passphrase, usingDefault) = effectivePassphrase(passphraseInput)
                val roomId = roomIdFromPassphrase(passphrase)
                val key = withContext(Dispatchers.Default) {
                    RoomKey.derive(passphrase.toCharArray(), roomId.wireBytes())
                }
                val session = GuestSession(
                    hostAddress = ip.trim(),
                    port = DEFAULT_PORT,
                    roomId = roomId,
                    key = key,
                    nickname = nickname,
                    timeline = timeline,
                    receiveDir = receiveDir,
                    scope = scope,
                )
                session.connect()

                guest = session
                startKeepAlive("已加入 ${ip.trim()} 的房间")
                _state.value = _state.value.copy(
                    mode = ChatMode.JOINED,
                    connected = true,
                    busy = false,
                    hostAddress = ip.trim(),
                    port = DEFAULT_PORT,
                    selfName = nickname.value,
                    usingDefaultPassphrase = usingDefault,
                    notice = "已加入房间",
                )
                observe(session.messages, session.peers, session.transfers, session.notices, session.state)
            } catch (e: Exception) {
                withContext(Dispatchers.IO) { runCatching { guest?.close() } }
                guest = null
                fail(e.message ?: "加入房间失败")
            }
        }
    }

    fun leave() {
        collectors?.cancel()
        collectors = null
        host?.stop()
        guest?.close()
        host = null
        guest = null
        stopKeepAlive()
        _state.value = _state.value.copy(
            mode = ChatMode.IDLE,
            connected = false,
            peers = emptyList(),
            // 离开就清空：不然再进另一个房间会把上一场的消息当成本场的历史
            messages = emptyList(),
            transfers = emptyMap(),
            hostAddress = "",
            selfName = "",
            notice = null,
            busy = false,
        )
    }

    // ---------------- 发送 ----------------

    fun sendText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val sent = when (_state.value.mode) {
            ChatMode.HOSTING -> host?.sendText(trimmed) == true
            ChatMode.JOINED -> guest?.sendText(trimmed) == true
            ChatMode.IDLE -> false
        }
        if (!sent) _state.value = _state.value.copy(error = "未连接，无法发送")
    }

    fun sendFile(uri: Uri) {
        scope.launch {
            val app = getApplication<Application>()
            var temp: File? = null
            try {
                val name = displayName(uri) ?: "file"
                val target = File(app.cacheDir, "send_${System.currentTimeMillis()}_$name")
                temp = target
                withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("无法读取所选文件")
                }
                when (_state.value.mode) {
                    ChatMode.HOSTING -> {
                        val count = host?.sendFile(target, name) ?: 0
                        if (count == 0) fail("没有已连接的对端")
                    }
                    ChatMode.JOINED -> guest?.sendFile(target, name)
                    ChatMode.IDLE -> fail("未连接，无法发送")
                }
            } catch (e: Exception) {
                fail("发送文件失败：${e.message}")
            } finally {
                temp?.delete()
            }
        }
    }

    fun clearNotice() {
        _state.value = _state.value.copy(notice = null)
    }

    /** 打开收到的文件；只有接收完成、且有本地路径的文件才可点。 */
    fun openFile(ref: com.lans.chat.core.transport.FileRef) {
        val path = ref.path ?: return
        val context = getApplication<Application>()
        val intent = FileOpener.openIntent(context, java.io.File(path)) ?: run {
            fail("文件已不在，可能被清理了")
            return
        }
        runCatching { context.startActivity(intent) }
            .onFailure { fail("没有能打开「${ref.name}」的应用") }
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null)
    }

    override fun onCleared() {
        super.onCleared()
        host?.stop()
        guest?.close()
        stopKeepAlive()
        scope.cancel()
    }

    // ---------------- 前台服务 ----------------

    /** 聊天期间让进程活着；失败不影响会话本身。 */
    private fun startKeepAlive(text: String) {
        val context: Context = getApplication()
        runCatching {
            ContextCompat.startForegroundService(context, ChatForegroundService.intent(context, text))
        }
    }

    private fun stopKeepAlive() {
        val context: Context = getApplication()
        runCatching { context.stopService(Intent(context, ChatForegroundService::class.java)) }
    }

    // ---------------- 内部 ----------------

    private fun observe(
        messages: kotlinx.coroutines.flow.StateFlow<List<ChatMessage>>,
        peers: kotlinx.coroutines.flow.StateFlow<List<PeerInfo>>,
        transfers: kotlinx.coroutines.flow.StateFlow<Map<String, TransferProgress>>,
        notices: kotlinx.coroutines.flow.SharedFlow<String>,
        sessionState: kotlinx.coroutines.flow.StateFlow<SessionState>,
    ) {
        collectors?.cancel()
        collectors = scope.launch {
            launch { messages.collect { _state.value = _state.value.copy(messages = it) } }
            launch { peers.collect { _state.value = _state.value.copy(peers = it) } }
            launch { transfers.collect { _state.value = _state.value.copy(transfers = it) } }
            launch {
                sessionState.collect { state ->
                    _state.value = _state.value.copy(connected = state == SessionState.CONNECTED)
                }
            }
            launch {
                notices.collect { text -> _state.value = _state.value.copy(notice = text) }
            }
        }
    }

    /** 空口令用内置口令，并在界面明确提示风险。 */
    private fun effectivePassphrase(raw: String): Pair<String, Boolean> {
        val trimmed = raw.trim()
        return if (trimmed.isEmpty()) DEFAULT_PASSPHRASE to true else trimmed to false
    }

    private fun displayName(uri: Uri): String? {
        val app = getApplication<Application>()
        return runCatching {
            app.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else null
            }
        }.getOrNull()
    }

    private fun fail(message: String) {
        _state.value = _state.value.copy(busy = false, error = message)
    }
}
