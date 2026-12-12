package com.lans.chat.core.discovery

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import kotlin.coroutines.coroutineContext
import java.util.Collections

/**
 * 房主侧的发现应答器：收到匹配口令的探测就回一条房间信息。
 *
 * 只回房间标识、端口、人数与昵称——不把口令或密钥的任何派生值放进广播，
 * 因为 UDP 广播是同网段谁都能收到的。
 *
 * 关键点：**每块网卡各绑一个 socket**。
 *
 * 手机开热点时常同时连着另一路 Wi-Fi（或蜂窝），若只开一个 socket 并绑定
 * 0.0.0.0，系统只会在其中一块网卡上把广播递给我们 —— 开热点那台手机
 * 可能刚好收不到热点网卡上的探测。逐网卡绑定源地址即可两边都收。
 */
class DiscoveryResponder(
    private val roomId: ByteArray,
    private val port: Int,
    private val nickname: String,
    private val peerCount: () -> Int,
    private val scope: CoroutineScope,
    private val bindPort: Int = DiscoveryProtocol.PORT,
    private val useAllInterfaces: Boolean = true,
) {

    private val sockets = mutableListOf<DatagramSocket>()
    private var job: Job? = null

    /** 实际绑定的端口；传 0 时由系统分配，测试据此拿真实端口。 */
    var boundPort: Int = bindPort
        private set

    fun start(): DiscoveryResponder {
        if (job != null) return this

        val bound = mutableListOf<DatagramSocket>()
        if (useAllInterfaces) {
            // 一块网卡绑失败（端口被别的进程占了、网卡刚断开）不该影响其他网卡
            for (route in BroadcastSend.routes()) {
                runCatching {
                    bound += DatagramSocket(null).apply {
                        reuseAddress = true
                        bind(InetSocketAddress(route.target.address, bindPort))
                    }
                }
            }
        }
        // 兜底：至少要有一个能收包的 socket，否则整个发现功能静默失效
        if (bound.isEmpty()) {
            bound += DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(bindPort))
            }
        }
        sockets += bound
        boundPort = bound.firstOrNull { it.localPort != 0 }?.localPort ?: bindPort

        job = scope.launch(Dispatchers.IO) {
            coroutineScope {
                sockets.forEach { udp ->
                    launch { receiveLoop(udp) }
                }
            }
        }
        return this
    }

    private suspend fun receiveLoop(udp: DatagramSocket) {
        // isActive 只能从协程上下文拿；这里每块网卡一个独立循环
        while (coroutineContext.isActive && !udp.isClosed) {
            val buffer = ByteArray(256)
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                udp.receive(packet)
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {
                continue
            }
            val probe = DiscoveryProtocol.decodeProbe(packet.data, packet.length) ?: continue
            if (!probe.contentEquals(roomId)) continue

            val reply = DiscoveryProtocol.encodeReply(
                roomId = roomId,
                port = port,
                peerCount = peerCount(),
                nickname = nickname,
            )
            // 从收到探测的那个 socket 回：源地址才对得上，对端不用做任何猜测
            runCatching {
                udp.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        sockets.forEach { runCatching { it.close() } }
        sockets.clear()
    }
}

/**
 * 客户端侧扫描：在每块可用网卡上并行广播探测，收集一段时间内的应答。
 *
 * 逐网卡绑定是关键：未绑定网卡的 socket 会走默认路由，
 * 开了移动数据时会从蜂窝网卡发出去，热点里的对方收不到。详见 [BroadcastSend]。
 *
 * @param targets 仅测试用；给定时只往这些地址发单播，不再枚举网卡。
 */
suspend fun discoverRooms(
    roomId: ByteArray,
    timeoutMs: Long = DiscoveryProtocol.DEFAULT_TIMEOUT_MS,
    port: Int = DiscoveryProtocol.PORT,
    targets: List<InetAddress>? = null,
): List<DiscoveryProtocol.DiscoveredRoom> = withContext(Dispatchers.IO) {
    val probe = DiscoveryProtocol.encodeProbe(roomId)
    val results = Collections.synchronizedMap(LinkedHashMap<String, DiscoveryProtocol.DiscoveredRoom>())

    fun collect(address: InetAddress, data: ByteArray, length: Int) {
        val reply = DiscoveryProtocol.decodeReply(data, length) ?: return
        if (!reply.roomId.contentEquals(roomId)) return
        val host = address.hostAddress ?: return
        results["$host:${reply.port}"] = DiscoveryProtocol.DiscoveredRoom(
            hostAddress = host,
            port = reply.port,
            nickname = reply.nickname,
            peerCount = reply.peerCount,
        )
    }

    if (targets != null) {
        // 测试路径：单播到指定地址，保持原有语义
        val socket = DatagramSocket()
        try {
            socket.broadcast = true
            socket.soTimeout = 200
            targets.forEach { address ->
                runCatching { socket.send(DatagramPacket(probe, probe.size, address, port)) }
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val buffer = ByteArray(512)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                collect(packet.address, packet.data, packet.length)
            }
        } finally {
            runCatching { socket.close() }
        }
        return@withContext results.values.toList()
    }

    val routes = BroadcastSend.routes()
    if (routes.isEmpty()) return@withContext emptyList()

    // 并行：一块网卡慢不该拖住另一块；总耗时仍是 timeoutMs
    coroutineScope {
        routes.forEach { route ->
            launch { BroadcastSend.probe(route, probe, port, timeoutMs, ::collect) }
        }
    }
    results.values.toList()
}
