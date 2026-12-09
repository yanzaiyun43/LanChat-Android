package com.lans.chat.core.discovery

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * 房主侧的发现应答器：收到匹配口令的探测就回一条房间信息。
 *
 * 只回房间标识、端口、人数与昵称——不把口令或密钥的任何派生值放进广播，
 * 因为 UDP 广播是同网段谁都能收到的。
 */
class DiscoveryResponder(
    private val roomId: ByteArray,
    private val port: Int,
    private val nickname: String,
    private val peerCount: () -> Int,
    private val scope: CoroutineScope,
    private val bindPort: Int = DiscoveryProtocol.PORT,
) {

    private var socket: DatagramSocket? = null
    private var job: Job? = null

    /** 实际绑定的端口；传 0 时由系统分配，测试据此拿真实端口。 */
    var boundPort: Int = bindPort
        private set

    fun start(): DiscoveryResponder {
        if (job != null) return this
        val udp = DatagramSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(bindPort))
        }
        socket = udp
        boundPort = udp.localPort

        job = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(256)
            while (isActive && !udp.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    udp.receive(packet)
                } catch (e: Exception) {
                    break
                }
                val probe = DiscoveryProtocol.decodeProbe(packet.data, packet.length) ?: continue
                if (!probe.contentEquals(roomId)) continue

                val reply = DiscoveryProtocol.encodeReply(
                    roomId = roomId,
                    port = port,
                    peerCount = peerCount(),
                    nickname = nickname,
                )
                runCatching {
                    udp.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
                }
            }
        }
        return this
    }

    fun stop() {
        job?.cancel()
        job = null
        runCatching { socket?.close() }
        socket = null
    }
}

/**
 * 客户端侧扫描：广播探测，收集一段时间内的应答。
 *
 * @param targets 仅测试用；默认向所有网卡的广播地址与 255.255.255.255 发。
 */
suspend fun discoverRooms(
    roomId: ByteArray,
    timeoutMs: Long = DiscoveryProtocol.DEFAULT_TIMEOUT_MS,
    port: Int = DiscoveryProtocol.PORT,
    targets: List<InetAddress>? = null,
): List<DiscoveryProtocol.DiscoveredRoom> = withContext(Dispatchers.IO) {
    val results = LinkedHashMap<String, DiscoveryProtocol.DiscoveredRoom>()
    val socket = DatagramSocket()
    try {
        socket.broadcast = true
        socket.soTimeout = 200

        val probe = DiscoveryProtocol.encodeProbe(roomId)
        val destinations = targets ?: broadcastAddresses()
        destinations.forEach { address ->
            // 某个网卡发不出去不该影响其他网卡
            runCatching { socket.send(DatagramPacket(probe, probe.size, address, port)) }
        }

        val deadline = System.currentTimeMillis() + timeoutMs
        val buffer = ByteArray(512)
        while (System.currentTimeMillis() < deadline) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (_: SocketTimeoutException) {
                continue
            }
            val reply = DiscoveryProtocol.decodeReply(packet.data, packet.length) ?: continue
            if (!reply.roomId.contentEquals(roomId)) continue

            val host = packet.address.hostAddress ?: continue
            results["$host:${reply.port}"] = DiscoveryProtocol.DiscoveredRoom(
                hostAddress = host,
                port = reply.port,
                nickname = reply.nickname,
                peerCount = reply.peerCount,
            )
        }
    } finally {
        runCatching { socket.close() }
    }
    results.values.toList()
}

/** 所有网卡的广播地址；拿不到就退回全局广播。 */
private fun broadcastAddresses(): List<InetAddress> {
    val addresses = LinkedHashSet<InetAddress>()
    runCatching {
        NetworkInterface.getNetworkInterfaces().toList().forEach { nif ->
            if (!nif.isUp || nif.isLoopback) return@forEach
            runCatching { nif.interfaceAddresses }.getOrNull()?.forEach { address ->
                address.broadcast?.let { addresses += it }
            }
        }
    }
    runCatching { addresses += InetAddress.getByName("255.255.255.255") }
    return addresses.toList()
}
