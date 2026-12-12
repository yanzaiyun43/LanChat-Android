package com.lans.chat.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import com.lans.chat.AppForeground
import com.lans.chat.ChatForegroundService
import com.lans.chat.MessageNotifier
import com.lans.chat.core.application.MessageTimeline
import com.lans.chat.core.discovery.DiscoveryResponder
import com.lans.chat.core.storage.MessageStore
import com.lans.chat.core.discovery.discoverRooms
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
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
    private var reconnectJob: Job? = null
    private var responder: DiscoveryResponder? = null

    /** 历史记录：房间标识 → JSONL 文件。 */
    private val store by lazy {
        MessageStore(java.io.File(getApplication<Application>().filesDir, "history"))
    }
    private var historyKey = ""
    private var history: List<ChatMessage> = emptyList()
    private val persistedIds = mutableSetOf<String>()
    private var multicastLock: WifiManager.MulticastLock? = null

    /** 用户主动离开时为真：用来区分「用户要退出」和「链路断了应该重连」。 */
    private var leaving = false

    private val _state = MutableStateFlow(
        ChatUiState(localIp = localIpv4(getApplication()))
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

        leaving = false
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
                loadHistory(roomId.value)
                startDiscovery(roomId.wireBytes(), session.boundPort, nickname.value)
                startKeepAlive("房间已开启 · 端口 ${session.boundPort}")
                _state.value = _state.value.copy(
                    mode = ChatMode.HOSTING,
                    connected = true,
                    busy = false,
                    port = session.boundPort,
                    localIp = localIpv4(getApplication()),
                    selfName = nickname.value,
                    maxPeers = maxPeers,
                    messages = history,
                    usingDefaultPassphrase = usingDefault,
                    notice = "房间已开启，把本机地址和口令告诉对方",
                )
                observe(
                    session.messages,
                    session.peers,
                    session.transfers,
                    session.receipts,
                    session.notices,
                    session.state,
                )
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

        leaving = false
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
                loadHistory(roomId.value)
                startKeepAlive("已加入 ${ip.trim()} 的房间")
                _state.value = _state.value.copy(
                    mode = ChatMode.JOINED,
                    connected = true,
                    busy = false,
                    hostAddress = ip.trim(),
                    port = DEFAULT_PORT,
                    selfName = nickname.value,
                    messages = history,
                    usingDefaultPassphrase = usingDefault,
                    notice = "已加入房间",
                )
                observe(
                    session.messages,
                    session.peers,
                    session.transfers,
                    session.receipts,
                    session.notices,
                    session.state,
                )
            } catch (e: Exception) {
                withContext(Dispatchers.IO) { runCatching { guest?.close() } }
                guest = null
                fail(e.message ?: "加入房间失败")
            }
        }
    }

    fun leave() {
        leaving = true
        stopDiscovery()
        reconnectJob?.cancel()
        reconnectJob = null
        collectors?.cancel()
        collectors = null
        host?.stop()
        guest?.close()
        host = null
        guest = null
        stopKeepAlive()
        // 历史缓存也清掉：它属于上一个房间，换房间再载入
        history = emptyList()
        persistedIds.clear()
        historyKey = ""
        _state.value = _state.value.copy(
            mode = ChatMode.IDLE,
            connected = false,
            peers = emptyList(),
            // 界面清空，但磁盘上的历史保留，下次进同一房间会重新载入
            messages = emptyList(),
            transfers = emptyMap(),
            receipts = emptyMap(),
            rooms = emptyList(),
            selfName = "",
            reconnecting = false,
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
        stopDiscovery()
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

    /**
     * 断线后自动重连：1/2/4/8/16 秒退避，最多 5 次。
     *
     * 只在「已加入」时重连：房主是监听方，没有可重连的对象。
     */
    private fun scheduleReconnect() {
        if (leaving) return
        if (_state.value.mode != ChatMode.JOINED) return
        val session = guest ?: return
        if (reconnectJob?.isActive == true) return

        reconnectJob = scope.launch {
            var attempt = 0
            while (isActive && attempt < MAX_RECONNECT_ATTEMPTS && !leaving) {
                attempt++
                val waitMs = 1_000L shl (attempt - 1)
                _state.value = _state.value.copy(
                    connected = false,
                    reconnecting = true,
                    notice = "连接断开，${waitMs / 1000} 秒后重连（第 $attempt 次）",
                )
                delay(waitMs)
                if (leaving) break

                val result = runCatching { session.reconnect() }
                if (result.isSuccess) {
                    startKeepAlive("已重新回到房间")
                    _state.value = _state.value.copy(
                        connected = true,
                        reconnecting = false,
                        notice = "已重新连接到房主",
                    )
                    return@launch
                }
                if (attempt >= MAX_RECONNECT_ATTEMPTS) {
                    _state.value = _state.value.copy(reconnecting = false)
                    fail("重连失败：${result.exceptionOrNull()?.message ?: "房主可能已关闭房间"}")
                }
            }
            if (_state.value.reconnecting) {
                _state.value = _state.value.copy(reconnecting = false)
            }
        }
    }

    /** 只有不在前台时才提醒；前台收到消息，界面本身就会刷新。 */
    private fun notifyIfBackground(fresh: List<ChatMessage>) {
        if (AppForeground.visible) return
        val incoming = fresh.filter { !it.mine }
        val last = incoming.lastOrNull() ?: return
        MessageNotifier.notifyMessage(
            context = getApplication(),
            sender = last.sender.ifBlank { "对方" },
            text = if (last.kind == com.lans.chat.core.transport.MessageKind.FILE) "[文件] ${last.file?.name.orEmpty()}" else last.text,
            unread = incoming.size,
        )
    }

    /** 把本应用加进电池优化白名单：长挂机时不被系统冻结。 */
    fun requestIgnoreBatteryOptimizations() {
        val app = getApplication<Application>()
        val power = app.getSystemService(PowerManager::class.java)
        if (power?.isIgnoringBatteryOptimizations(app.packageName) == true) {
            _state.value = _state.value.copy(notice = "已经在电池优化白名单内，无需再设置")
            return
        }
        val intent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:" + app.packageName),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { app.startActivity(intent) }
            .onFailure { fail("系统没有提供电池优化入口，请到设置里手动允许后台运行") }
    }

    private suspend fun loadHistory(roomKey: String) {
        val loaded = withContext(Dispatchers.IO) { store.load(roomKey) }
        historyKey = roomKey
        history = loaded
        persistedIds.clear()
        persistedIds += loaded.map { it.id.value }
    }

    private fun mergeHistory(incoming: List<ChatMessage>): List<ChatMessage> {
        if (history.isEmpty()) return incoming
        val ids = history.map { it.id.value }.toSet()
        return history + incoming.filter { it.id.value !in ids }
    }

    /** 用当前口令派生房间标识后广播扫描；只列出同口令的房间。 */
    fun scanRooms(passphraseInput: String) {
        if (_state.value.scanning) return
        _state.value = _state.value.copy(scanning = true, error = null)
        // 扫描端才是收广播的一方，没这个锁很多机型直接收不到
        acquireMulticastLock()
        scope.launch {
            val (passphrase, _) = effectivePassphrase(passphraseInput)
            val roomId = roomIdFromPassphrase(passphrase)
            val rooms = runCatching { discoverRooms(roomId.wireBytes()) }.getOrDefault(emptyList())
            _state.value = _state.value.copy(
                scanning = false,
                rooms = rooms,
                notice = if (rooms.isEmpty()) null else "找到 ${rooms.size} 个房间",
            )
            if (rooms.isEmpty()) {
                _state.value = _state.value.copy(error = scanFailureHint())
            }
            // 扫描结束就放开锁：它会让 Wi-Fi 芯片持续收包，长期持有很耗电
            releaseMulticastLockQuietly()
        }
    }

    /** 扫描用完即放；开房期间的那把锁由 stopDiscovery 负责。 */
    private fun releaseMulticastLockQuietly() {
        if (_state.value.mode == ChatMode.IDLE) {
            multicastLock?.let { lock ->
                runCatching { if (lock.isHeld) lock.release() }
            }
            multicastLock = null
        }
    }

    /**
     * 扫不到房间时给一句能直接照做的提示。
     *
     * 泛泛地写「确认在同一 Wi-Fi」没有用：开热点的那个人根本不在
     * 同一个 Wi-Fi 里，他就是 Wi-Fi。热点下的真实障碍通常是
     * 客户端侧的「随机 MAC」或 AP 隔离，所以这里点名说。
     */
    private fun scanFailureHint(): String {
        val context = getApplication<Application>()
        val onHotspot = runCatching { isHotspotActive(context) }.getOrDefault(false)
        val ip = localIpv4(context)
        return if (onHotspot) {
            "扫不到：本机开着热点。请在对方手机上关闭「随机 MAC」后重连，或直接手填本机地址 $ip"
        } else {
            "扫不到：确认对方已开房、口令一致；若对方开热点，请关掉「随机 MAC」后重连，或手填房主地址"
        }
    }

    private fun startDiscovery(roomId: ByteArray, port: Int, nickname: String) {
        stopDiscovery()
        acquireMulticastLock()
        responder = runCatching {
            DiscoveryResponder(
                roomId = roomId,
                port = port,
                nickname = nickname,
                peerCount = { _state.value.peers.size },
                scope = scope,
            ).start()
        }.getOrNull()
    }

    private fun stopDiscovery() {
        responder?.stop()
        responder = null
        multicastLock?.let { lock ->
            runCatching { if (lock.isHeld) lock.release() }
        }
        multicastLock = null
    }

    /** 很多机型收不到广播是因为没拿这个锁；拿不到也不致命。 */
    private fun acquireMulticastLock() {
        if (multicastLock != null) return
        val wifi = getApplication<Application>().applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        multicastLock = runCatching {
            wifi.createMulticastLock("lanchat-discovery").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
    }

    private fun observe(
        messages: kotlinx.coroutines.flow.StateFlow<List<ChatMessage>>,
        peers: kotlinx.coroutines.flow.StateFlow<List<PeerInfo>>,
        transfers: kotlinx.coroutines.flow.StateFlow<Map<String, TransferProgress>>,
        receipts: kotlinx.coroutines.flow.StateFlow<Map<String, Set<String>>>,
        notices: kotlinx.coroutines.flow.SharedFlow<String>,
        sessionState: kotlinx.coroutines.flow.StateFlow<SessionState>,
    ) {
        collectors?.cancel()
        collectors = scope.launch {
            launch {
                messages.collect { incoming ->
                    val merged = mergeHistory(incoming)
                    _state.value = _state.value.copy(messages = merged)
                    val fresh = incoming.filter { persistedIds.add(it.id.value) }
                    if (fresh.isNotEmpty()) {
                        val key = historyKey
                        scope.launch(Dispatchers.IO) { store.append(key, fresh) }
                        notifyIfBackground(fresh)
                    }
                }
            }
            launch { peers.collect { _state.value = _state.value.copy(peers = it) } }
            launch { transfers.collect { _state.value = _state.value.copy(transfers = it) } }
            launch { receipts.collect { _state.value = _state.value.copy(receipts = it) } }
            launch {
                sessionState.collect { state ->
                    _state.value = _state.value.copy(connected = state == SessionState.CONNECTED)
                    if (state == SessionState.CLOSED) scheduleReconnect()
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

    private companion object {
        /** 退避重试的总次数：1+2+4+8+16 秒，总共约半分锐。 */
        const val MAX_RECONNECT_ATTEMPTS = 5
    }
}
