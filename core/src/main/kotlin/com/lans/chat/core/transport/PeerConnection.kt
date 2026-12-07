package com.lans.chat.core.transport

import com.lans.chat.core.security.AuthenticationFailed
import com.lans.chat.core.security.RoomKey
import com.lans.chat.core.wire.DecodeResult
import com.lans.chat.core.wire.FrameCodec
import com.lans.chat.core.wire.FrameStreamDecoder
import com.lans.chat.core.wire.FrameType
import com.lans.chat.core.wire.WireFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedOutputStream
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 一条已建立的连接。
 *
 * 职责只有三件：把字节流拆成帧、把帧写出去、关闭时通知一次。
 * 任何业务语义（谁发的、要不要转发、怎么落盘）都由上层决定，这里不碰。
 *
 * 线程模型：读循环跑在 [scope] 的 IO 调度器上；写入用互斥锁串行化，
 * 因此多协程同时发帧不会交叉写出半个帧。
 */
class PeerConnection(
    val socket: Socket,
    private val scope: CoroutineScope,
    private val key: RoomKey?,
    private val listener: Listener,
) {

    interface Listener {
        fun onFrame(connection: PeerConnection, frame: WireFrame)

        /** 连接关闭，只会收到一次。 */
        fun onClosed(connection: PeerConnection, cause: Throwable?) {}
    }

    private val decoder = FrameStreamDecoder()
    private val writeMutex = Mutex()
    private val output = BufferedOutputStream(socket.getOutputStream())
    private val closed = AtomicBoolean(false)

    /** 允许叠加多个监听者：会话负责业务，传输管理器只管文件帧。 */
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<Listener>().apply { add(listener) }

    private var readerJob: Job? = null

    fun addListener(listener: Listener): PeerConnection = apply { listeners += listener }

    val remoteAddress: String
        get() = runCatching { socket.inetAddress?.hostAddress ?: "unknown" }.getOrDefault("unknown")

    fun start(): PeerConnection = apply {
        readerJob = scope.launch(Dispatchers.IO) { readLoop() }
    }

    suspend fun send(frame: WireFrame) {
        if (closed.get()) throw ProtocolException("连接已关闭")
        writeMutex.withLock {
            output.write(FrameCodec.encode(frame))
            output.flush()
        }
    }

    suspend fun sendPlain(type: FrameType, streamId: Int, payload: ByteArray) {
        send(WireFrame(type.code, streamId, false, payload))
    }

    /** 加密后发送；[plain] 是明文载荷。 */
    suspend fun sendSealed(type: FrameType, streamId: Int, plain: ByteArray) {
        val roomKey = key ?: throw ProtocolException("连接未持有密钥，无法加密")
        send(WireFrame(type.code, streamId, true, roomKey.seal(plain)))
    }

    /**
     * 解密载荷。未加密的帧原样返回；解密失败返回 null（口令不一致或密文被篡改）。
     * 这里**不抛异常**：单帧解不开不应该让整条连接崩掉。
     */
    fun openPayload(frame: WireFrame): ByteArray? {
        // 明文帧（HELLO/REJECT 等）原样返回，不能拿去解密
        if (!frame.encrypted) return frame.payload
        val roomKey = key ?: return null
        return try {
            roomKey.open(frame.payload)
        } catch (e: AuthenticationFailed) {
            null
        }
    }

    fun close(cause: Throwable? = null) {
        closeInternal(cause)
    }

    private suspend fun readLoop() {
        var cause: Throwable? = null
        try {
            socket.tcpNoDelay = true
            val input = socket.getInputStream()
            val buffer = ByteArray(READ_BUFFER)
            while (!closed.get()) {
                val read = input.read(buffer)
                if (read < 0) {
                    cause = ProtocolException("对端关闭了连接")
                    break
                }
                if (read == 0) continue
                decoder.feed(buffer, 0, read)
                drainFrames()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            cause = t
        } finally {
            closeInternal(cause)
        }
    }

    private fun drainFrames() {
        while (true) {
            when (val result = decoder.next()) {
                is DecodeResult.Frame -> listeners.forEach { it.onFrame(this, result.frame) }
                is DecodeResult.NeedMore -> return
                // 损坏帧已被丢弃，继续扫描下一帧
                is DecodeResult.Corrupt -> Unit
                is DecodeResult.VersionMismatch ->
                    throw ProtocolException("协议版本不支持：对端 ${result.actual}，本端 ${result.supported}")
            }
        }
    }

    private fun closeInternal(cause: Throwable?) {
        if (!closed.compareAndSet(false, true)) return
        readerJob?.cancel()
        try {
            socket.close()
        } catch (_: Exception) {
            // 关闭失败无补救手段，忽略即可
        }
        listeners.forEach { it.onClosed(this, cause) }
    }

    private companion object {
        const val READ_BUFFER = 16 * 1024
    }
}
