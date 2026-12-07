package com.lans.chat.core.transport

import com.lans.chat.core.domain.Nickname
import com.lans.chat.core.domain.PeerId
import com.lans.chat.core.domain.RoomId
import java.nio.ByteBuffer
import java.security.MessageDigest

/** 线协议版本，与帧头 version 字段一致。 */
const val PROTOCOL_VERSION: Int = 3

/** 拒绝原因码：对端只能看到数字与一句人话，不泄漏内部状态。 */
enum class RejectionCode(val wire: Int) {
    PASSPHRASE_MISMATCH(1),
    UNSUPPORTED_VERSION(2),
    ROOM_FULL(3),
    ROOM_CLOSED(4),
    MALFORMED(5),
    ;

    companion object {
        fun fromWire(value: Int): RejectionCode? = entries.firstOrNull { it.wire == value }
    }
}

data class Hello(
    val versionMin: Int,
    val versionMax: Int,
    val roomId: ByteArray,
    val nickname: Nickname,
)

data class Welcome(
    val peerId: PeerId,
    val nickname: Nickname,
)

data class Reject(
    val code: RejectionCode,
    val reason: String,
)

/** 房间标识的线上形态：定长 16 字节，双向由同一函数派生。 */
fun RoomId.wireBytes(): ByteArray =
    MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .copyOf(ROOM_ID_BYTES)

/** 未设口令时使用的内置口令；界面必须明确提示风险。 */
const val DEFAULT_PASSPHRASE: String = "LanChat@2026"

/**
 * 由口令推出房间标识。
 *
 * 这样界面不需要用户再记一串「房间号」：双方口令一致即同一房间。
 * 代价是同一局域网下两个不同房间用同一口令会合并，这与共享口令的信任模型一致。
 */
fun roomIdFromPassphrase(passphrase: String): RoomId {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(passphrase.toByteArray(Charsets.UTF_8))
    val hex = digest.copyOf(9).joinToString("") { "%02x".format(it) }
    return RoomId("r-$hex")
}

const val ROOM_ID_BYTES: Int = 16

/**
 * 握手载荷编解码。
 *
 * - `HELLO` 明文：对端要先能读到版本与房间号，才能给出「版本不支持」这类可读的拒绝
 * - `WELCOME` 密文：密钥不对时对端解不开，于是「口令错误」不需要额外字段
 * - `REJECT` 明文：失败原因必须能被对端读懂
 *
 * 解码一律返回 null 表示格式非法，不抛异常给上层。
 */
object HandshakeCodec {

    private const val MAX_NAME_BYTES = 96

    fun encodeHello(hello: Hello): ByteArray {
        val name = hello.nickname.value.toByteArray(Charsets.UTF_8)
        require(name.size <= MAX_NAME_BYTES) { "昵称过长" }
        return ByteBuffer.allocate(2 + ROOM_ID_BYTES + 1 + name.size).apply {
            put(hello.versionMin.toByte())
            put(hello.versionMax.toByte())
            put(hello.roomId)
            put(name.size.toByte())
            put(name)
        }.array()
    }

    fun decodeHello(payload: ByteArray): Hello? = runCatching {
        val buffer = ByteBuffer.wrap(payload)
        val min = buffer.get().toInt() and 0xFF
        val max = buffer.get().toInt() and 0xFF
        val roomId = ByteArray(ROOM_ID_BYTES).also { buffer.get(it) }
        val nameLength = buffer.get().toInt() and 0xFF
        if (nameLength == 0 || nameLength > MAX_NAME_BYTES) return null
        val nameBytes = ByteArray(nameLength).also { buffer.get(it) }
        val nickname = Nickname.ofOrNull(String(nameBytes, Charsets.UTF_8)) ?: return null
        if (buffer.hasRemaining()) return null
        Hello(min, max, roomId, nickname)
    }.getOrNull()

    fun encodeWelcome(welcome: Welcome): ByteArray {
        val name = welcome.nickname.value.toByteArray(Charsets.UTF_8)
        require(name.size <= MAX_NAME_BYTES) { "昵称过长" }
        return ByteBuffer.allocate(2 + 1 + name.size).apply {
            putShort(welcome.peerId.value.toShort())
            put(name.size.toByte())
            put(name)
        }.array()
    }

    fun decodeWelcome(payload: ByteArray): Welcome? = runCatching {
        val buffer = ByteBuffer.wrap(payload)
        val peerId = PeerId(buffer.getShort().toInt() and 0xFFFF)
        val nameLength = buffer.get().toInt() and 0xFF
        if (nameLength == 0 || nameLength > MAX_NAME_BYTES) return null
        val nameBytes = ByteArray(nameLength).also { buffer.get(it) }
        val nickname = Nickname.ofOrNull(String(nameBytes, Charsets.UTF_8)) ?: return null
        if (buffer.hasRemaining()) return null
        Welcome(peerId, nickname)
    }.getOrNull()

    fun encodeReject(reject: Reject): ByteArray {
        val reason = reject.reason.take(MAX_REASON_CHARS).toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(2 + reason.size).apply {
            put(reject.code.wire.toByte())
            put(reason.size.toByte())
            put(reason)
        }.array()
    }

    fun decodeReject(payload: ByteArray): Reject? = runCatching {
        val buffer = ByteBuffer.wrap(payload)
        val code = RejectionCode.fromWire(buffer.get().toInt() and 0xFF) ?: return null
        val length = buffer.get().toInt() and 0xFF
        val bytes = ByteArray(length).also { buffer.get(it) }
        Reject(code, String(bytes, Charsets.UTF_8))
    }.getOrNull()

    private const val MAX_REASON_CHARS = 60
}

/** 协议层错误：握手失败或帧格式异常，调用方应关闭连接。 */
class ProtocolException(message: String, cause: Throwable? = null) : Exception(message, cause)
