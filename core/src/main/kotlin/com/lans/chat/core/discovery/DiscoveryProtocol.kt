package com.lans.chat.core.discovery

import java.nio.ByteBuffer

/**
 * 局域网发现的报文格式。
 *
 * 发现只在同网段有效，所以用 UDP 广播而不是组播：组播还需要 WifiManager 的组播锁，
 * 广播最多只需要一个多播锁就能收，兼容性更好。
 *
 * 报文里带房间标识：只应答「口令相同」的探测，避免列出自己根本进不去的房间。
 */
object DiscoveryProtocol {

    /** 发现用固定端口，与聊天端口分开，互不干扰。 */
    const val PORT = 9877

    const val VERSION = 3
    const val ROOM_ID_BYTES = 16
    const val DEFAULT_TIMEOUT_MS = 1_500L

    /** 单次探测最多等这么久；广播是不可靠的，等太久也没用。 */
    private val PROBE_MAGIC = byteArrayOf(0x4C, 0x43, 0x33, 0x44) // "LC3D"
    private val REPLY_MAGIC = byteArrayOf(0x4C, 0x43, 0x33, 0x52) // "LC3R"
    private const val MAX_NICKNAME_BYTES = 64

    /** 探测：`"LC3D" | version | roomId(16)`。 */
    fun encodeProbe(roomId: ByteArray): ByteArray {
        require(roomId.size == ROOM_ID_BYTES) { "房间标识必须是 $ROOM_ID_BYTES 字节" }
        return ByteBuffer.allocate(4 + 1 + ROOM_ID_BYTES).apply {
            put(PROBE_MAGIC)
            put(VERSION.toByte())
            put(roomId)
        }.array()
    }

    fun decodeProbe(bytes: ByteArray, length: Int): ByteArray? = runCatching {
        if (length != 4 + 1 + ROOM_ID_BYTES) return null
        if (!bytes.copyOfRange(0, 4).contentEquals(PROBE_MAGIC)) return null
        if (bytes[4].toInt() != VERSION) return null
        bytes.copyOfRange(5, 5 + ROOM_ID_BYTES)
    }.getOrNull()

    /** 应答：`"LC3R" | version | roomId(16) | port(2) | peerCount(1) | nameLen(1) | name`。 */
    fun encodeReply(roomId: ByteArray, port: Int, peerCount: Int, nickname: String): ByteArray {
        val name = nickname.toByteArray(Charsets.UTF_8).let {
            if (it.size > MAX_NICKNAME_BYTES) it.copyOf(MAX_NICKNAME_BYTES) else it
        }
        return ByteBuffer.allocate(4 + 1 + ROOM_ID_BYTES + 2 + 1 + 1 + name.size).apply {
            put(REPLY_MAGIC)
            put(VERSION.toByte())
            put(roomId)
            putShort(port.toShort())
            put(peerCount.coerceIn(0, 255).toByte())
            put(name.size.toByte())
            put(name)
        }.array()
    }

    data class Reply(
        val roomId: ByteArray,
        val port: Int,
        val peerCount: Int,
        val nickname: String,
    )

    fun decodeReply(bytes: ByteArray, length: Int): Reply? = runCatching {
        val minimum = 4 + 1 + ROOM_ID_BYTES + 2 + 1 + 1
        if (length < minimum) return null
        if (!bytes.copyOfRange(0, 4).contentEquals(REPLY_MAGIC)) return null
        if (bytes[4].toInt() != VERSION) return null

        val buffer = ByteBuffer.wrap(bytes, 0, length)
        buffer.position(5)
        val roomId = ByteArray(ROOM_ID_BYTES).also { buffer.get(it) }
        val port = buffer.short.toInt() and 0xFFFF
        val peerCount = buffer.get().toInt() and 0xFF
        val nameLength = buffer.get().toInt() and 0xFF
        if (nameLength > MAX_NICKNAME_BYTES || buffer.remaining() != nameLength) return null
        val name = ByteArray(nameLength).also { buffer.get(it) }

        Reply(roomId, port, peerCount, String(name, Charsets.UTF_8))
    }.getOrNull()

    /** 一条被发现的房间。 */
    data class DiscoveredRoom(
        val hostAddress: String,
        val port: Int,
        val nickname: String,
        val peerCount: Int,
    )
}
