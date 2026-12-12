package com.lans.chat.core.discovery

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.net.SocketTimeoutException

/**
 * 按网卡发送 UDP 广播。
 *
 * 为什么必须逐网卡绑定，而不是 `DatagramSocket().apply { broadcast = true }`：
 *
 * 开了移动数据的手机，默认路由是蜂窝网卡而不是 Wi-Fi。未绑定网卡的 socket
 * 发往 255.255.255.255 时按默认路由走，包会直接从蜂窝网卡出去 ——
 * 同一个热点下的另一台手机永远收不到。这就是「开热点扫不到房间」最常见的原因。
 *
 * 绑定源地址（而不是靠 setNetworkInterface）是必须的：后者在部分机型上对
 * UDP 广播不生效，仍然走默认路由。
 */
internal object BroadcastSend {

    /** 一块网卡上可用于发送探测的信息。 */
    data class Target(
        val address: Inet4Address,
        val broadcast: InetAddress?,
    )

    /** 一块网卡 + 它的目标信息。 */
    data class Route(val nif: NetworkInterface, val target: Target) {
        override fun toString(): String =
            "${nif.name} ${target.address.hostAddress} -> ${target.broadcast?.hostAddress ?: "-"}"
    }

    /**
     * 列出所有可发送的网卡。
     *
     * 跳过蜂窝、隧道与回环：往蜂窝发广播既无意义，也可能被系统直接丢弃，
     * 还会白白拉长扫描时间。
     */
    fun routes(): List<Route> {
        val all = allRoutes()
        val usable = all.filterNot { isVirtual(it.nif) }
        // 过滤后一块不剩就退回全部：某些机型的热点网卡命名不合常规，
        // 宁可多试一块，也不能让发现功能静默失效
        return usable.ifEmpty { all }
    }

    private fun allRoutes(): List<Route> {
        val result = mutableListOf<Route>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }
            .getOrDefault(emptyList())
        for (nif in interfaces) {
            val up = runCatching { nif.isUp }.getOrDefault(false)
            val loop = runCatching { nif.isLoopback }.getOrDefault(true)
            if (!up || loop) continue
            val v4: InterfaceAddress = runCatching { nif.interfaceAddresses }.getOrNull()
                ?.firstOrNull { it.address is Inet4Address && !it.address.isLoopbackAddress }
                ?: continue
            result += Route(nif, Target(v4.address as Inet4Address, v4.broadcast))
        }
        return result
    }

    /** 蜂窝与隧道网卡的常见命名；命中则跳过。 */
    private fun isVirtual(nif: NetworkInterface): Boolean {
        val name = runCatching { nif.name.lowercase() }.getOrDefault("")
        return CELLULAR_PREFIXES.any { name.startsWith(it) } ||
            VIRTUAL_HINTS.any { name.contains(it) }
    }

    private val CELLULAR_PREFIXES = listOf("rmnet", "ccmni", "pdp", "wwan", "clat", "v4-")
    private val VIRTUAL_HINTS = listOf("dummy", "tun", "tap", "ppp")

    /**
     * 在单块网卡上发出探测并收集应答。
     *
     * 每块网卡一个独立 socket：绑定源地址后回包也会从这个地址收回，
     * 不会出现「从 Wi-Fi 发出去、回包却按蜂窝路由回来」的错位。
     */
    suspend fun probe(
        route: Route,
        payload: ByteArray,
        port: Int,
        timeoutMs: Long,
        onReply: (address: InetAddress, data: ByteArray, length: Int) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val source = route.target.address
        val socket = runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(source, 0))
            }
        }.getOrNull() ?: return@withContext

        try {
            socket.soTimeout = 200
            for (dest in destinations(route)) {
                runCatching { socket.send(DatagramPacket(payload, payload.size, dest, port)) }
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                // 每轮新建缓冲：上一轮的包可能正被上层读取
                val buffer = ByteArray(512)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: SocketException) {
                    break
                }
                onReply(packet.address, packet.data, packet.length)
            }
        } finally {
            runCatching { socket.close() }
        }
    }

    /**
     * 一次探测要发往的地址。
     *
     * 定向广播（如 192.168.43.255）与全局广播（255.255.255.255）都发：
     * 热点子网掩码各家不一，单发一个可能落在网段外，两份成本可以忽略。
     *
     * 另外单独补一份发往本机地址：部分容器与虚拟接口会丢弃自己发出去的广播，
     * 而局域网另一台设备并不受此影响。这一份只在**同一台机器上**有意义，
     * 多一个包不会伤害真实场景。
     */
    fun destinations(route: Route): List<InetAddress> = buildList {
        route.target.broadcast?.let { add(it) }
        runCatching { add(InetAddress.getByName("255.255.255.255")) }
        // 局域网内两台设备靠上面两个就够；这里补本机地址是为了可测试性
        add(route.target.address)
    }.distinctBy { it.hostAddress }
}
