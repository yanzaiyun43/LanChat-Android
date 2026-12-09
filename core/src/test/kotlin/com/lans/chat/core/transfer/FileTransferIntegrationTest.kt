package com.lans.chat.core.transfer

import com.lans.chat.core.domain.PeerId
import com.lans.chat.core.domain.TransferId
import com.lans.chat.core.security.RoomKey
import com.lans.chat.core.transport.PeerConnection
import com.lans.chat.core.transport.TransferProgress
import com.lans.chat.core.transport.TransferStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 文件传输端到端：真实 socket、真实加密、真实落盘。
 *
 * 重点验证两件事：
 * 1. 传完之后两个文件逐字节一致
 * 2. 已有断点时，从断点续传，且最终文件仍然一致
 */
class FileTransferIntegrationTest {

    private lateinit var scope: CoroutineScope
    private lateinit var root: File

    @BeforeEach
    fun setUp() {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        root = Files.createTempDirectory("lanchat-transfer").toFile()
    }

    @AfterEach
    fun tearDown() {
        scope.cancel()
        root.deleteRecursively()
    }

    private fun key(): RoomKey = RoomKey.derive("1234".toCharArray(), ByteArray(16) { 7 }, iterations = 1_000)

    /** 起一对已连接的 PeerConnection（服务端 accept + 客户端 connect）。 */
    private suspend fun withPair(key: RoomKey, block: suspend (sender: PeerConnection, receiver: PeerConnection) -> Unit) {
        val server = ServerSocket(0)
        val accepted = CompletableDeferred<PeerConnection>()
        scope.launch {
            val socket = server.accept()
            val connection = PeerConnection(socket, scope, key, object : PeerConnection.Listener {
                override fun onFrame(connection: PeerConnection, frame: com.lans.chat.core.wire.WireFrame) = Unit
            })
            accepted.complete(connection.start())
        }

        val clientSocket = withContextIO {
            Socket().apply {
                tcpNoDelay = true
                connect(InetSocketAddress("127.0.0.1", server.localPort), 2_000)
            }
        }
        val sender = PeerConnection(clientSocket, scope, key, object : PeerConnection.Listener {
            override fun onFrame(connection: PeerConnection, frame: com.lans.chat.core.wire.WireFrame) = Unit
        }).start()
        val receiver = accepted.await()

        try {
            block(sender, receiver)
        } finally {
            sender.close()
            receiver.close()
            server.close()
        }
    }

    private suspend fun <T> withContextIO(block: () -> T): T = kotlinx.coroutines.withContext(Dispatchers.IO) { block() }

    private fun randomFile(name: String, size: Int): File {
        val file = File(root, name)
        file.writeBytes(Random(42).nextBytes(size))
        return file
    }

    @Test
    fun `完整传输后文件逐字节一致`() = runBlocking {
        val source = randomFile("source.bin", 300 * 1024)
        val receiveDir = File(root, "received").apply { mkdirs() }
        val completed = CompletableDeferred<File>()

        withPair(key()) { sender, receiver ->
            receiver.addListener(
                InboundTransferManager(
                    peerId = PeerId(1),
                    receiveDir = receiveDir,
                    scope = scope,
                    onCompleted = { _, file, _ -> completed.complete(file) },
                )
            )
            val outbound = OutboundFileSender(sender, scope)
            sender.addListener(outbound)

            val result = outbound.send(source, fileName = "movie.bin")

            assertEquals(0, result.startChunk)
            assertEquals(5, result.chunksSent, "300KB / 64KB 应为 5 片")

            val received = withTimeout(10_000) { completed.await() }
            assertEquals("movie.bin", received.name)
            assertContentEquals(source.readBytes(), received.readBytes(), "文件内容必须一致")
        }
    }

    @Test
    fun `丢了一片时接收方请求补发并最终一致`() = runBlocking {
        val source = randomFile("lossy.bin", 300 * 1024)
        val receiveDir = File(root, "received-lossy").apply { mkdirs() }
        val completed = CompletableDeferred<File>()
        val notes = CopyOnWriteArrayList<String>()

        val server = ServerSocket(0)
        val receiverReady = CompletableDeferred<PeerConnection>()
        scope.launch {
            val socket = server.accept()
            val connection = PeerConnection(socket, scope, key(), object : PeerConnection.Listener {
                override fun onFrame(connection: PeerConnection, frame: com.lans.chat.core.wire.WireFrame) = Unit
            })
            receiverReady.complete(connection.start())
        }

        // 代理拦住第 3 个 FILE_CHUNK（0x32），模拟链路丢包
        val proxy = droppingProxy(server.localPort, dropType = 0x32, dropOccurrence = 2)
        val clientSocket = withContextIO {
            Socket().apply {
                tcpNoDelay = true
                connect(InetSocketAddress("127.0.0.1", proxy.localPort), 2_000)
            }
        }
        val sender = PeerConnection(clientSocket, scope, key(), object : PeerConnection.Listener {
            override fun onFrame(connection: PeerConnection, frame: com.lans.chat.core.wire.WireFrame) = Unit
        }).start()
        val receiver = receiverReady.await()

        receiver.addListener(
            InboundTransferManager(
                peerId = PeerId(1),
                receiveDir = receiveDir,
                scope = scope,
                onCompleted = { _, file, _ -> completed.complete(file) },
                onNotice = { notes += it },
            )
        )
        val outbound = OutboundFileSender(sender, scope)
        sender.addListener(outbound)

        try {
            val result = outbound.send(source, fileName = "lossy.bin")
            // 主循环只发一轮，补发是单独的行为，不应计入一次性发送片数
            assertEquals(5, result.chunksSent)

            val received = withTimeout(20_000) { completed.await() }
            assertContentEquals(source.readBytes(), received.readBytes(), "补发后必须逐字节一致")
            assertTrue(notes.any { it.contains("请求补发") }, "接收侧应当请求过补发：$notes")
        } finally {
            sender.close()
            receiver.close()
            proxy.close()
            server.close()
        }
    }

    /** 在 TCP 链路上丢掉指定帧类型的第 N 次出现，模拟真实丢包。 */
    private fun droppingProxy(upstreamPort: Int, dropType: Int, dropOccurrence: Int): ServerSocket {
        val proxy = ServerSocket(0)
        scope.launch(Dispatchers.IO) {
            runCatching {
                val client = proxy.accept()
                val upstream = Socket().apply {
                    tcpNoDelay = true
                    connect(InetSocketAddress("127.0.0.1", upstreamPort), 2_000)
                }
                scope.launch(Dispatchers.IO) {
                    runCatching { pump(upstream.getInputStream(), client.getOutputStream(), null, 0) }
                }
                pump(client.getInputStream(), upstream.getOutputStream(), dropType, dropOccurrence)
            }
        }
        return proxy
    }

    private fun pump(input: InputStream, output: OutputStream, dropType: Int?, dropAt: Int) {
        var matched = 0
        val header = ByteArray(FRAME_HEADER_BYTES)
        try {
            while (true) {
                if (!readExactly(input, header, header.size)) break
                val type = header[3].toInt() and 0xFF
                val length =
                    ((header[10].toInt() and 0xFF) shl 24) or
                        ((header[11].toInt() and 0xFF) shl 16) or
                        ((header[12].toInt() and 0xFF) shl 8) or
                        (header[13].toInt() and 0xFF)
                val payload = ByteArray(length)
                if (!readExactly(input, payload, length)) break

                val drop = dropType != null && type == dropType && matched++ == dropAt
                if (!drop) {
                    output.write(header)
                    output.write(payload)
                    output.flush()
                }
            }
        } catch (_: Exception) {
            // 连接关闭即正常结束
        }
    }

    private fun readExactly(input: InputStream, buffer: ByteArray, count: Int): Boolean {
        var offset = 0
        while (offset < count) {
            val read = input.read(buffer, offset, count - offset)
            if (read < 0) return false
            offset += read
        }
        return true
    }

    private companion object {
        /** v3 帧头的定长部分：magic(2)+version(1)+type(1)+flags(1)+reserved(1)+stream(4)+len(4)+crc(4)。 */
        const val FRAME_HEADER_BYTES = 18
    }

    @Test
    fun `收发进度随分片递增并最终等于文件大小`() = runBlocking {
        val source = randomFile("progress.bin", 300 * 1024)
        val receiveDir = File(root, "received-progress").apply { mkdirs() }
        val completed = CompletableDeferred<File>()
        val sent = CopyOnWriteArrayList<Long>()
        val received = CopyOnWriteArrayList<TransferProgress>()

        withPair(key()) { sender, receiver ->
            receiver.addListener(
                InboundTransferManager(
                    peerId = PeerId(1),
                    receiveDir = receiveDir,
                    scope = scope,
                    onCompleted = { _, file, _ -> completed.complete(file) },
                    onProgress = { received += it },
                )
            )
            val outbound = OutboundFileSender(sender, scope)
            sender.addListener(outbound)

            outbound.send(source, fileName = "p.bin") { sent += it }
            withTimeout(10_000) { completed.await() }
        }

        assertTrue(sent.size >= 2, "发送侧应多次回报进度：$sent")
        assertEquals(sent.sorted(), sent.toList(), "发送进度必须单调不减")
        assertEquals(source.length(), sent.last(), "最后应正好等于文件大小")

        assertTrue(received.any { it.status == TransferStatus.RUNNING }, "接收侧应有中间进度")
        assertEquals(source.length(), received.last().doneBytes)
        assertEquals(TransferStatus.DONE, received.last().status)
        assertTrue(received.all { it.doneBytes <= source.length() }, "进度不应超过 100%")
    }

    @Test
    fun `有断点时从断点续传`() = runBlocking {
        val source = randomFile("source2.bin", 300 * 1024)
        val receiveDir = File(root, "received2").apply { mkdirs() }
        val completed = CompletableDeferred<File>()
        val transferId = TransferId.random()

        // 模拟上次中断：已收前 4 片，断点也是 4
        val seeded = source.readBytes().copyOf(4 * 64 * 1024)
        File(receiveDir, "${transferId.value}.part").writeBytes(seeded)
        File(receiveDir, "${transferId.value}.ckpt").writeText("4")

        withPair(key()) { sender, receiver ->
            receiver.addListener(
                InboundTransferManager(
                    peerId = PeerId(1),
                    receiveDir = receiveDir,
                    scope = scope,
                    onCompleted = { _, file, _ -> completed.complete(file) },
                )
            )
            val outbound = OutboundFileSender(sender, scope)
            sender.addListener(outbound)

            val result = outbound.send(source, fileName = "resumed.bin", transferId = transferId)

            assertEquals(4, result.startChunk, "应从第 4 片开始")
            assertEquals(1, result.chunksSent, "只剩最后一片需要发送")

            val received = withTimeout(10_000) { completed.await() }
            assertContentEquals(source.readBytes(), received.readBytes(), "续传后文件必须一致")
        }
    }

    @Test
    fun `断点超前于数据时回退`() = runBlocking {
        val source = randomFile("source3.bin", 300 * 1024)
        val receiveDir = File(root, "received3").apply { mkdirs() }
        val completed = CompletableDeferred<File>()
        val transferId = TransferId.random()

        // 断点写 5，但磁盘上只有 3 片的数据：应回退到 3
        File(receiveDir, "${transferId.value}.part").writeBytes(source.readBytes().copyOf(3 * 64 * 1024))
        File(receiveDir, "${transferId.value}.ckpt").writeText("5")

        withPair(key()) { sender, receiver ->
            receiver.addListener(
                InboundTransferManager(
                    peerId = PeerId(1),
                    receiveDir = receiveDir,
                    scope = scope,
                    onCompleted = { _, file, _ -> completed.complete(file) },
                )
            )
            val outbound = OutboundFileSender(sender, scope)
            sender.addListener(outbound)

            val result = outbound.send(source, fileName = "recovered.bin", transferId = transferId)

            assertEquals(3, result.startChunk, "断点不能超前于真实数据")
            val received = withTimeout(10_000) { completed.await() }
            assertContentEquals(source.readBytes(), received.readBytes())
        }
    }
}
