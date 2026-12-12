package com.lans.chat.ui

import android.content.Context
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * 取本机可被对方访问的 IPv4。
 *
 * 不用 `WifiManager.connectionInfo.ipAddress`：开热点时它返回的是
 * 本机作为**客户端**连的路由器地址，或者 `0.0.0.0` —— 热点场景下
 * 这个值毫无用处，热点本身的网关地址（常见 192.168.43.1）根本拿不到。
 * 所以这里一律走网卡枚举，并优先挑热点/软 AP 网卡。
 */
fun localIpv4(context: Context? = null): String {
    // WifiManager 只在「正常连 Wi-Fi」时可靠，作为兜底保留
    val fromWifi = context?.let { ctx ->
        runCatching {
            val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val raw = wifi?.connectionInfo?.ipAddress ?: 0
            if (raw == 0) null else (0..3).joinToString(".") { ((raw shr (it * 8)) and 0xFF).toString() }
        }.getOrNull()
    }

    val candidates = collectIpv4()
    if (candidates.isEmpty()) return fromWifi ?: "127.0.0.1"

    // 热点网卡优先：这几类命名在 Android 上分别对应软 AP / 热点
    val hotspot = candidates.firstOrNull { (name, _) -> isHotspotInterface(name) }
    if (hotspot != null) return hotspot.second

    // 其次是非蜂窝的本地地址（普通 Wi-Fi）
    val lan = candidates.firstOrNull { (name, _) -> !isCellularInterface(name) }
    if (lan != null) return lan.second

    return fromWifi ?: candidates.first().second
}

private fun collectIpv4(): List<Pair<String, String>> {
    val result = mutableListOf<Pair<String, String>>()
    val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList().orEmpty() }
        .getOrDefault(emptyList())
    for (nif in interfaces) {
        val up = runCatching { nif.isUp }.getOrDefault(false)
        val loop = runCatching { nif.isLoopback }.getOrDefault(true)
        if (!up || loop) continue
        for (address in nif.inetAddresses) {
            if (address is Inet4Address && !address.isLoopbackAddress) {
                address.hostAddress?.let { result += nif.name to it }
            }
        }
    }
    return result
}

/** 软 AP 网卡的常见命名：开热点时这条才是对方能连的地址。 */
private fun isHotspotInterface(name: String): Boolean {
    val n = name.lowercase()
    return listOf("ap", "softap", "wlan1", "swlan", "p2p").any { n == it || n.startsWith(it) }
}

/** 蜂窝网卡：它的地址对方连不上，只在没有别的选择时才用。 */
private fun isCellularInterface(name: String): Boolean {
    val n = name.lowercase()
    return listOf("rmnet", "ccmni", "pdp", "wwan", "clat").any { n.startsWith(it) }
}

/**
 * 当前是否处于「本机开热点、别人连我」的状态。
 *
 * 只用于给界面换一句更准确的提示：热点下让用户去连"同一个 Wi-Fi"
 * 是错的，他本来就是 WiFi 的提供方。
 */
fun isHotspotActive(context: Context): Boolean {
    return runCatching {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return@runCatching false
        val method = wifi.javaClass.getMethod("isWifiApEnabled")
        method.isAccessible = true
        method.invoke(wifi) as? Boolean ?: false
    }.getOrDefault(false)
}
