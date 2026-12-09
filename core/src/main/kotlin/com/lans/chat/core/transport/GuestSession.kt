package com.lans.chat.core.transport

import com.lans.chat.core.application.MessageTimeline
import com.lans.chat.core.domain.Clock
import com.lans.chat.core.domain.Message
import com.lans.chat.core.domain.MessageId
import com.lans.chat.core.domain.Nickname
import com.lans.chat.core.domain.Outcome
import com.lans.chat.core.domain.PeerId
import com.lans.chat.core.domain.RoomId
import com.lans.chat.core.domain.SystemMonotonicClock
import com.lans.chat.core.domain.TransferId
import com.lans.chat.core.security.RoomKey
import com.lans.chat.core.transfer.InboundTransferManager
import com.lans.chat.core.transfer.OutboundFileSender
import com.lans.chat.core.wire.FrameType
import com.lans.chat.core.wire.StreamIds
import com.lans.chat.core.wire.WireFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/**
 * 客户端会话：连上房主、完成握手、收发文本。
 *
 * 与房主侧的差别：客户端不认识其他对端，因此收到消息时 `senderId` 为 null，
 * 只保留发送者名字快照（见 `Message.senderId` 的注释）。
 */
class GuestSession(
    private val hostAddress: String,
    private val port: Int,
    private val roomId: RoomId,
    private val key: RoomKey,
    private val nickname: Nickname,
    private val timeline: MessageTimeline,
    private val receiveDir: File,
    private val scope: CoroutineScope,
    private val clock: Clock = SystemMonotonicClock,
    private val connectTimeoutMs: Int = 5_000,
    private val heartbeatIntervalMs: Long = 30_000,
) {

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _peers = MutableStateFlow<List<PeerInfo>>(emptyList())
    val peers: StateFlow<List<PeerInfo>> = _peers.asStateFlow()

    private val _state = MutableStateFlow(SessionState.IDLE)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val notices: SharedFlow<String> = _notices.asSharedFlow()

    /** 传输进度，按传输号索引；界面用它画进度条。 */
    private val _transfers = MutableStateFlow<Map<String, TransferProgress>>(emptyMap())
    val transfers: StateFlow<Map<String, TransferProgress>> = _transfers.asStateFlow()

    private var connection: PeerConnection? = null
    private var myPeerId: PeerId? = null
    private var heartbeatJob: kotlinx.coroutines.Job? = null
    private var outboundSender: OutboundFileSender? = null

    private sealed interface HandshakeResult {
        data class Ok(val welcome: Welcome) : HandshakeResult
        data class Failed(val reason: String) : HandshakeResult
    }

    private val handshake = CompletableDeferred<HandshakeResult>()

    /** 建立连接并完成握手；失败抛 [SessionFailed]（口令错误、版本不符、房间满等）。 */
    suspend fun connect() {
        _state.value = SessionState.CONNECTING
        // 注意：必须在 apply 之外先算出目标地址。
        // 若写成 Socket().apply { connect(InetSocketAddress(hostAddress, port)) }，
        // 里面的 `port` 会解析成 Socket.port（未连接时为 0），变成一个必现的连接失败。
        val target = InetSocketAddress(hostAddress, this.port)
        val socket = withContext(Dispatchers.IO) {
            Socket().apply {
                tcpNoDelay = true
                connect(target, connectTimeoutMs)
            }
        }
        val conn = PeerConnection(socket, scope, key, Listener())
        connection = conn
        conn.start()

        conn.sendPlain(
            FrameType.HELLO,
            StreamIds.CONTROL,
            HandshakeCodec.encodeHello(
                Hello(PROTOCOL_VERSION, PROTOCOL_VERSION, roomId.wireBytes(), nickname)
            ),
        )

        val result = try {
            withTimeout(connectTimeoutMs.toLong()) { handshake.await() }
        } catch (e: Exception) {
            conn.close(e)
            _state.value = SessionState.CLOSED
            throw SessionFailed("连接超时或握手未完成", e)
        }

        when (result) {
            is HandshakeResult.Ok -> {
                myPeerId = result.welcome.peerId
                _state.value = SessionState.CONNECTED
                _peers.value = listOf(PeerInfo(result.welcome.peerId, nickname.value))
                appendSystem("你已加入房间")
                startHeartbeat(conn)

                conn.addListener(
                    InboundTransferManager(
                        peerId = result.welcome.peerId,
                        receiveDir = receiveDir,
                        scope = scope,
                        clock = clock,
                        onNotice = { _notices.tryEmit(it) },
                        onCompleted = { id, file, size ->
                            appendLocal(
                                ChatMessage(
                                    MessageId.random(),
                                    "房主",
                                    "",
                                    clock.now(),
                                    mine = false,
                                    kind = MessageKind.FILE,
                                    file = FileRef(id.value, file.name, size, file.absolutePath),
                                )
                            )
                        },
                        onProgress = ::updateProgress,
                    )
                )
                val sender = OutboundFileSender(conn, scope)
                conn.addListener(sender)
                outboundSender = sender
            }
            is HandshakeResult.Failed -> {
                conn.close()
                _state.value = SessionState.CLOSED
                throw SessionFailed(result.reason)
            }
        }
    }

    fun sendText(text: String): Boolean {
        val trimmed = text.trim()
        val conn = connection ?: return false
        if (trimmed.isEmpty()) return false

        val id = MessageId.random()
        val payload = TextPayload.encode(TextMessage(id, nickname, trimmed))
        appendLocal(ChatMessage(id, nickname.value, trimmed, clock.now(), mine = true))
        scope.launch {
            runCatching {
                conn.send(WireFrame(FrameType.TEXT.code, StreamIds.TEXT, true, key.seal(payload)))
            }
        }
        return true
    }

    /** 发文件给房主。失败抛异常，由调用方提示。 */
    suspend fun sendFile(file: File, fileName: String = file.name): Boolean {
        val sender = outboundSender ?: return false
        val transferId = TransferId.random()
        val totalBytes = file.length()
        updateProgress(TransferProgress(transferId.value, fileName, totalBytes, 0L, incoming = false))
        try {
            sender.send(file, fileName, transferId) { done ->
                updateProgress(TransferProgress(transferId.value, fileName, totalBytes, done, incoming = false))
            }
        } catch (e: Exception) {
            updateProgress(
                TransferProgress(
                    transferId.value, fileName, totalBytes, 0L,
                    incoming = false, status = TransferStatus.FAILED,
                )
            )
            throw e
        }
        updateProgress(
            TransferProgress(
                transferId.value, fileName, totalBytes, totalBytes,
                incoming = false, status = TransferStatus.DONE,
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
                file = FileRef(transferId.value, fileName, totalBytes),
            )
        )
        return true
    }

    fun close() {
        heartbeatJob?.cancel()
        connection?.close()
        connection = null
        _state.value = SessionState.CLOSED
    }

    /**
     * 客户端主动发心跳：房主侧靠入站帧续命，不发心跳会被判成失联。
     * 间隔取超时阈值的 1/3，留出两次重传机会。
     */
    private fun startHeartbeat(conn: PeerConnection) {
        heartbeatJob?.cancel()
        val period = maxOf(100L, heartbeatIntervalMs / 3)
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(period)
                runCatching { conn.sendPlain(FrameType.PING, StreamIds.CONTROL, ByteArray(0)) }
            }
        }
    }

    private inner class Listener : PeerConnection.Listener {
        override fun onFrame(connection: PeerConnection, frame: WireFrame) {
            when (frame.typeCode) {
                FrameType.WELCOME.code -> {
                    val payload = connection.openPayload(frame)
                    if (payload == null) {
                        handshake.complete(HandshakeResult.Failed("口令不一致，无法解密欢迎消息"))
                        return
                    }
                    val welcome = HandshakeCodec.decodeWelcome(payload)
                    handshake.complete(
                        if (welcome == null) HandshakeResult.Failed("欢迎消息格式错误")
                        else HandshakeResult.Ok(welcome)
                    )
                }
                FrameType.REJECT.code -> {
                    val reject = HandshakeCodec.decodeReject(frame.payload)
                    handshake.complete(HandshakeResult.Failed(reject?.reason ?: "房主拒绝了连接"))
                }
                FrameType.TEXT.code -> onText(connection, frame)
                FrameType.SYSTEM.code -> {
                    val payload = connection.openPayload(frame) ?: return
                    appendSystem(String(payload, Charsets.UTF_8))
                }
                FrameType.PING.code -> scope.launch {
                    runCatching { connection.sendPlain(FrameType.PONG, StreamIds.CONTROL, ByteArray(0)) }
                }
                FrameType.BYE.code -> connection.close()
                else -> Unit
            }
        }

        override fun onClosed(connection: PeerConnection, cause: Throwable?) {
            if (!handshake.isCompleted) {
                handshake.complete(HandshakeResult.Failed(cause?.message ?: "连接被关闭"))
            }
            _state.value = SessionState.CLOSED
            _notices.tryEmit(cause?.message ?: "连接已断开")
        }
    }

    private fun onText(connection: PeerConnection, frame: WireFrame) {
        val payload = connection.openPayload(frame) ?: return
        val message = TextPayload.decode(payload) ?: return

        val accepted = Message.accept(message.id, null, message.senderName, message.text, clock.now())
        if (accepted !is Outcome.Ok) return
        if (!timeline.append(accepted.value)) return

        appendLocal(ChatMessage(message.id, message.senderName.value, message.text, clock.now(), mine = false))
    }

    private fun appendLocal(message: ChatMessage) {
        _messages.value = _messages.value + message
    }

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
}
