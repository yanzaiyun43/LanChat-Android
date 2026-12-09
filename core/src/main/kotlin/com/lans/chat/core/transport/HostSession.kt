package com.lans.chat.core.transport

import com.lans.chat.core.application.MessageTimeline
import com.lans.chat.core.domain.AdmissionCandidate
import com.lans.chat.core.domain.Clock
import com.lans.chat.core.domain.CloseCause
import com.lans.chat.core.domain.Message
import com.lans.chat.core.domain.MessageId
import com.lans.chat.core.domain.Nickname
import com.lans.chat.core.domain.Outcome
import com.lans.chat.core.domain.Peer
import com.lans.chat.core.domain.PeerId
import com.lans.chat.core.domain.Rejection
import com.lans.chat.core.domain.Room
import com.lans.chat.core.domain.StreamIdSpace
import com.lans.chat.core.domain.SystemMonotonicClock
import com.lans.chat.core.domain.TransferId
import com.lans.chat.core.security.RoomKey
import com.lans.chat.core.transfer.InboundTransferManager
import com.lans.chat.core.transfer.OutboundFileSender
import com.lans.chat.core.wire.FrameType
import com.lans.chat.core.wire.StreamIds
import com.lans.chat.core.wire.WireFrame
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 房主会话：监听、准入、转发、存活判定。
 *
 * 它只做编排，业务判断全在领域层：
 * - 谁能进来 → [Room.admit] + `CanAdmitPeer`
 * - 谁还活着 → [Peer.probe]
 * - 消息是否重复 → `MessageTimeline.append`
 *
 * 线程模型：网络读在 IO 协程；房间与名册用 `synchronized` 保护（操作极短，没有挂起调用）。
 */
class HostSession(
    port: Int,
    private val room: Room,
    private val key: RoomKey,
    private val nickname: Nickname,
    private val timeline: MessageTimeline,
    private val receiveDir: java.io.File,
    private val scope: CoroutineScope,
    private val clock: Clock = SystemMonotonicClock,
    private val heartbeatIntervalMs: Long = 30_000,
) {

    private val server = ServerSocket(port)

    val boundPort: Int get() = server.localPort

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _peers = MutableStateFlow<List<PeerInfo>>(emptyList())
    val peers: StateFlow<List<PeerInfo>> = _peers.asStateFlow()

    private val _state = MutableStateFlow(SessionState.IDLE)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val notices: SharedFlow<String> = _notices.asSharedFlow()

    /** 送达回执：消息号 → 确认收到的昵称。用 StateFlow 累计，晚订阅也不会错过。 */
    private val _receipts = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val receipts: StateFlow<Map<String, Set<String>>> = _receipts.asStateFlow()

    /** 传输进度，按传输号索引；界面用它画进度条。 */
    private val _transfers = MutableStateFlow<Map<String, TransferProgress>>(emptyMap())
    val transfers: StateFlow<Map<String, TransferProgress>> = _transfers.asStateFlow()

    /** 等待握手的连接。存在即表示该连接尚未完成 HELLO。 */
    private val pending = ConcurrentHashMap<PeerConnection, Unit>()
    private val live = ConcurrentHashMap<PeerId, PeerConnection>()
    private val peerStates = ConcurrentHashMap<PeerId, Peer>()
    private val peerNames = ConcurrentHashMap<PeerId, String>()
    private val outboundSenders = ConcurrentHashMap<PeerId, OutboundFileSender>()
    private val nextPeerId = AtomicInteger(1)

    /** 本机发出过的消息号；有界的，满了就丢最早的（只影响老消息的回执判定）。 */
    private val sentIds = LinkedHashSet<MessageId>()

    private var acceptJob: Job? = null
    private var monitorJob: Job? = null

    fun start(): HostSession = apply {
        _state.value = SessionState.CONNECTED
        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && !server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (e: Exception) {
                    break
                }
                val connection = PeerConnection(socket, scope, key, Listener())
                pending[connection] = Unit
                connection.start()
            }
        }
        monitorJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(maxOf(200, heartbeatIntervalMs / 2))
                probePeers()
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        monitorJob?.cancel()
        try {
            server.close()
        } catch (_: Exception) {
        }
        live.values.forEach { it.close() }
        live.clear()
        peerStates.clear()
        peerNames.clear()
        pending.keys.forEach { it.close() }
        pending.clear()
        _state.value = SessionState.CLOSED
    }

    /** 房主发言：本地回显并广播给所有对端。 */
    fun sendText(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val id = MessageId.random()
        val payload = TextPayload.encode(TextMessage(id, nickname, trimmed))
        val frame = WireFrame(FrameType.TEXT.code, StreamIds.TEXT, true, key.seal(payload))
        appendLocal(ChatMessage(id, nickname.value, trimmed, clock.now(), mine = true))
        rememberSent(id)
        scope.launch { broadcast(frame, except = null) }
        return true
    }

    /** 向每个对端各发一份；返回成功的份数。各对端并行，一个失败不影响其他。 */
    suspend fun sendFile(file: File, fileName: String = file.name): Int = coroutineScope {
        val targets = outboundSenders.toMap()
        if (targets.isEmpty()) return@coroutineScope 0

        // 同一传输号发给多个对端：进度按「已发字节之和 / 文件大小 × 对端数」汇总，
        // 界面上一张卡片就能反映全体进度，不会变成三张互相追赶的卡片。
        val transferId = TransferId.random()
        val totalBytes = file.length() * targets.size
        val doneByPeer = ConcurrentHashMap<PeerId, Long>()
        updateProgress(TransferProgress(transferId.value, fileName, totalBytes, 0L, incoming = false))

        val results = targets.map { (peerId, sender) ->
            async {
                runCatching {
                    sender.send(file, fileName, transferId) { peerDone ->
                        doneByPeer[peerId] = peerDone
                        updateProgress(
                            TransferProgress(
                                id = transferId.value,
                                name = fileName,
                                totalBytes = totalBytes,
                                doneBytes = doneByPeer.values.sum(),
                                incoming = false,
                            )
                        )
                    }
                }.fold(
                    onSuccess = { true },
                    onFailure = { error ->
                        emitNotice("发送给 ${peerNames[peerId] ?: "对端"} 失败：${error.message}")
                        false
                    },
                )
            }
        }.awaitAll()

        val sent = results.count { it }
        if (sent > 0) {
            updateProgress(
                TransferProgress(
                    id = transferId.value,
                    name = fileName,
                    totalBytes = totalBytes,
                    doneBytes = if (sent == targets.size) totalBytes else doneByPeer.values.sum(),
                    incoming = false,
                    status = TransferStatus.DONE,
                )
            )
            appendLocal(
                ChatMessage(
                    MessageId.random(),
                    nickname.value,
                    "",
                    clock.now(),
                    mine = true,
                    kind = MessageKind.FILE,
                    file = FileRef(transferId.value, fileName, file.length()),
                )
            )
        } else {
            updateProgress(
                TransferProgress(
                    transferId.value, fileName, totalBytes, 0L,
                    incoming = false, status = TransferStatus.FAILED,
                )
            )
        }
        sent
    }

    private fun onFileReceived(peerId: PeerId, transferId: TransferId, file: File, size: Long) {
        val name = peerNames[peerId] ?: "对端"
        appendLocal(
            ChatMessage(
                MessageId.random(),
                name,
                "",
                clock.now(),
                mine = false,
                kind = MessageKind.FILE,
                // 路径只在本机有意义：接收完才能用系统应用打开
                file = FileRef(transferId.value, file.name, size, file.absolutePath),
            )
        )
    }

    private inner class Listener : PeerConnection.Listener {
        override fun onFrame(connection: PeerConnection, frame: WireFrame) {
            if (pending.containsKey(connection)) {
                handleHandshake(connection, frame)
            } else {
                handleFrame(connection, frame)
            }
        }

        override fun onClosed(connection: PeerConnection, cause: Throwable?) {
            if (pending.remove(connection) != null) return
            val peerId = live.entries.firstOrNull { it.value === connection }?.key ?: return
            removePeer(peerId, CloseCause.LEFT)
        }
    }

    private fun handleHandshake(connection: PeerConnection, frame: WireFrame) {
        if (frame.typeCode != FrameType.HELLO.code) {
            reject(connection, RejectionCode.MALFORMED, "首帧必须是 HELLO")
            return
        }
        val hello = HandshakeCodec.decodeHello(frame.payload) ?: run {
            reject(connection, RejectionCode.MALFORMED, "握手格式错误")
            return
        }
        if (!hello.roomId.contentEquals(room.id.wireBytes())) {
            reject(connection, RejectionCode.MALFORMED, "房间不匹配")
            return
        }
        val overlap = hello.versionMin..hello.versionMax
        if (overlap.first > room.supportedVersions.last || overlap.last < room.supportedVersions.first) {
            reject(connection, RejectionCode.UNSUPPORTED_VERSION, "请升级到 v3")
            return
        }

        val peerId = PeerId(nextPeerId.getAndIncrement())
        val admitted = synchronized(room) {
            room.admit(AdmissionCandidate(peerId, hello.nickname, PROTOCOL_VERSION), clock.now())
        }
        if (admitted is Outcome.Rejected) {
            reject(connection, admitted.reason.toCode(), admitted.reason.toText())
            return
        }

        val peerOutcome = Peer.admit(peerId, hello.nickname, heartbeatIntervalMs, clock.now())
        val peer = when (peerOutcome) {
            is Outcome.Ok -> peerOutcome.value
            is Outcome.Rejected -> {
                reject(connection, peerOutcome.reason.toCode(), peerOutcome.reason.toText())
                return
            }
        }
        peer.markReady(clock.now())

        pending.remove(connection)
        live[peerId] = connection
        peerStates[peerId] = peer
        peerNames[peerId] = hello.nickname.value

        // 接收文件：一个连接一个管理器
        connection.addListener(
            InboundTransferManager(
                peerId = peerId,
                receiveDir = receiveDir,
                scope = scope,
                clock = clock,
                onNotice = ::emitNotice,
                onCompleted = { id, file, size -> onFileReceived(peerId, id, file, size) },
                onProgress = ::updateProgress,
            )
        )
        // 发送文件：复用同一个发送器，避免每次传文件都挂监听
        val sender = OutboundFileSender(connection, scope)
        outboundSenders[peerId] = sender
        connection.addListener(sender)

        scope.launch {
            runCatching {
                connection.sendSealed(
                    FrameType.WELCOME,
                    StreamIds.CONTROL,
                    HandshakeCodec.encodeWelcome(Welcome(peerId, hello.nickname)),
                )
            }
        }

        publishPeers()
        appendSystem("${hello.nickname.value} 加入了聊天")
        scope.launch { broadcastSystem("${hello.nickname.value} 加入了聊天", except = connection) }
    }

    private fun handleFrame(connection: PeerConnection, frame: WireFrame) {
        val peerId = live.entries.firstOrNull { it.value === connection }?.key ?: return
        peerStates[peerId]?.onInbound(clock.now())

        when (frame.typeCode) {
            FrameType.TEXT.code -> onText(connection, peerId, frame)
            FrameType.SYSTEM.code -> {
                val payload = connection.openPayload(frame) ?: return
                appendSystem(String(payload, Charsets.UTF_8))
            }
            FrameType.PING.code -> scope.launch {
                runCatching { connection.sendPlain(FrameType.PONG, StreamIds.CONTROL, EMPTY) }
            }
            FrameType.RECEIPT.code -> onReceipt(connection, frame)
            FrameType.PONG.code -> Unit
            FrameType.BYE.code -> connection.close()
            else -> Unit
        }
    }

    private fun onText(connection: PeerConnection, peerId: PeerId, frame: WireFrame) {
        val payload = connection.openPayload(frame) ?: run {
            emitNotice("有消息无法解密，请检查双方口令是否一致")
            return
        }
        val message = TextPayload.decode(payload) ?: return

        val accepted = Message.accept(message.id, peerId, message.senderName, message.text, clock.now())
        if (accepted !is Outcome.Ok) return

        // 时间线负责消息号幂等：重复到达不再展示，也不再二次转发
        if (!timeline.append(accepted.value)) return

        appendLocal(ChatMessage(message.id, message.senderName.value, message.text, clock.now(), mine = false))
        scope.launch { broadcast(frame, except = connection) }
        // 确认给发送者：对方界面据此显示「已送达」
        sendReceipt(connection, message.id, nickname.value)
    }

    private fun onReceipt(connection: PeerConnection, frame: WireFrame) {
        val payload = connection.openPayload(frame) ?: return
        val receipt = ReceiptPayload.decode(payload) ?: return
        val id = MessageId(receipt.messageId)

        if (isMine(id)) {
            recordReceipt(receipt)
            return
        }
        // 不是自己发的：按时间线反查原发送者，把回执转给真正该看到它的人
        val origin = timeline.find(id)?.senderId ?: return
        val target = live[origin] ?: return
        scope.launch { runCatching { target.send(frame) } }
    }

    private fun sendReceipt(connection: PeerConnection, id: MessageId, by: String) {
        scope.launch {
            runCatching {
                connection.sendSealed(
                    FrameType.RECEIPT,
                    StreamIds.CONTROL,
                    ReceiptPayload.encode(Receipt(id.value, by)),
                )
            }
        }
    }

    private fun rememberSent(id: MessageId) {
        synchronized(sentIds) {
            sentIds += id
            if (sentIds.size > MAX_SENT_TRACKED) sentIds.remove(sentIds.first())
        }
    }

    private fun isMine(id: MessageId): Boolean = synchronized(sentIds) { sentIds.contains(id) }

    private fun recordReceipt(receipt: Receipt) {
        val current = _receipts.value
        _receipts.value = current + (receipt.messageId to ((current[receipt.messageId] ?: emptySet()) + receipt.by))
    }

    private fun probePeers() {
        val now = clock.now()
        live.keys.toList().forEach { peerId ->
            val peer = peerStates[peerId] ?: return@forEach
            val result = peer.probe(now)
            if (result is Outcome.Ok && result.value is com.lans.chat.core.domain.ProbeResult.TimedOut) {
                removePeer(peerId, CloseCause.TIMED_OUT)
            }
        }
    }

    private fun removePeer(peerId: PeerId, cause: CloseCause) {
        val connection = live.remove(peerId) ?: return
        peerStates.remove(peerId)
        outboundSenders.remove(peerId)
        val name = peerNames.remove(peerId) ?: return
        connection.close()
        synchronized(room) { room.remove(peerId, cause, clock.now()) }
        publishPeers()
        val text = if (cause == CloseCause.TIMED_OUT) "$name 已离线（心跳超时）" else "$name 离开了聊天"
        appendSystem(text)
        scope.launch { broadcastSystem(text, except = null) }
    }

    private suspend fun broadcast(frame: WireFrame, except: PeerConnection?) {
        live.values.forEach { connection ->
            if (connection === except) return@forEach
            runCatching { connection.send(frame) }
        }
    }

    private suspend fun broadcastSystem(text: String, except: PeerConnection?) {
        live.values.forEach { connection ->
            if (connection === except) return@forEach
            runCatching { connection.sendSealed(FrameType.SYSTEM, StreamIds.CONTROL, text.toByteArray()) }
        }
    }

    private fun reject(connection: PeerConnection, code: RejectionCode, reason: String) {
        pending.remove(connection)
        scope.launch {
            runCatching {
                connection.sendPlain(
                    FrameType.REJECT,
                    StreamIds.CONTROL,
                    HandshakeCodec.encodeReject(Reject(code, reason)),
                )
            }
            connection.close()
        }
    }

    private fun publishPeers() {
        _peers.value = peerNames.entries
            .sortedBy { it.key.value }
            .map { PeerInfo(it.key, it.value) }
    }

    private fun appendLocal(message: ChatMessage) {
        // 单调时钟只用来算间隔，显示与落盘用的墙上时间在这里补齐
        val stamped =
            if (message.wallAt == 0L) message.copy(wallAt = System.currentTimeMillis()) else message
        _messages.value = _messages.value + stamped
    }

    /** 加入、离开、掉线这类事件进消息流，居中一行，不占气泡。 */
    private fun appendSystem(text: String) {
        appendLocal(
            ChatMessage(
                MessageId.random(),
                "",
                text,
                clock.now(),
                mine = false,
                kind = MessageKind.SYSTEM,
            )
        )
    }

    private fun updateProgress(progress: TransferProgress) {
        _transfers.value = _transfers.value + (progress.id to progress)
    }

    private fun emitNotice(text: String) {
        _notices.tryEmit(text)
    }

    private fun Rejection.toCode(): RejectionCode = when (this) {
        Rejection.ROOM_FULL -> RejectionCode.ROOM_FULL
        Rejection.ROOM_CLOSED -> RejectionCode.ROOM_CLOSED
        Rejection.UNSUPPORTED_VERSION -> RejectionCode.UNSUPPORTED_VERSION
        else -> RejectionCode.MALFORMED
    }

    private fun Rejection.toText(): String = when (this) {
        Rejection.ROOM_FULL -> "房间已满"
        Rejection.ROOM_CLOSED -> "房间已关闭"
        Rejection.UNSUPPORTED_VERSION -> "协议版本不支持"
        Rejection.DUPLICATE_PEER -> "该编号已被占用"
        else -> "无法加入"
    }

    private companion object {
        val EMPTY = ByteArray(0)

        /** 只跟踪这么多条自己发的消息，避免长时间运行后无限增长。 */
        const val MAX_SENT_TRACKED = 4096
    }
}
