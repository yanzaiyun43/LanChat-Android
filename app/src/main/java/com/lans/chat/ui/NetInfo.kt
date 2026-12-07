package com.lans.chat.ui

import android.content.Context
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * 取本机局域网 IPv4。
 *
 * 优先使用 WifiManager 给出的地址（部分机型上枚举网卡会拿到蜂窝或虚拟网卡），
 * 失败再退回到网卡枚举，最后退 127.0.0.1。
 */
fun localIpv4(context: Context? = null): String {
    context?.let { ctx ->
        runCatching {
            val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val address = wifi?.connectionInfo?.ipAddress ?: 0
            if (address != 0) {
                val ip = (0..3).joinToString(".") { index ->
                    ((address shr (index * 8)) and 0xFF).toString()
                }
                if (ip != "0.0.0.0") return ip
            }
        }
    }
    return runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching "127.0.0.1"
        for (iface in interfaces) {
            if (iface.isLoopback || !iface.isUp) continue
            for (address in iface.inetAddresses) {
                if (address is Inet4Address && !address.isLoopbackAddress) {
                    return@runCatching address.hostAddress ?: "127.0.0.1"
                }
            }
        }
        "127.0.0.1"
    }.getOrDefault("127.0.0.1")
}
