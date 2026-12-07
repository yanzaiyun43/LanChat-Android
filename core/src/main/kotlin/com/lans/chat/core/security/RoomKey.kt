package com.lans.chat.core.security

import java.nio.CharBuffer
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 解密失败：口令不一致或密文被篡改。两者对外**不可区分**，避免泄漏口令是否正确。 */
class AuthenticationFailed(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * 房间密钥：口令 + 房间标识派生出的不透明句柄。
 *
 * - 不暴露密钥字节，`toString` 永远不包含密钥
 * - 加密用 AES-256-GCM，随机 12 字节 nonce，密文格式 `nonce || ciphertext || tag`
 * - 解密失败一律抛 [AuthenticationFailed]，不返回部分明文
 */
class RoomKey private constructor(private val key: SecretKeySpec) {

    fun seal(plaintext: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_SIZE).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        return nonce + cipher.doFinal(plaintext)
    }

    fun open(sealed: ByteArray): ByteArray {
        if (sealed.size <= NONCE_SIZE + TAG_BYTES) {
            throw AuthenticationFailed("密文长度不足")
        }
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(TAG_BITS, sealed, 0, NONCE_SIZE),
        )
        return try {
            cipher.doFinal(sealed, NONCE_SIZE, sealed.size - NONCE_SIZE)
        } catch (e: AEADBadTagException) {
            throw AuthenticationFailed("认证失败：口令不一致或密文被篡改", e)
        } catch (e: GeneralSecurityException) {
            throw AuthenticationFailed("解密失败", e)
        }
    }

    /** 仅用于测试与跨进程恢复；生产代码不应调用。 */
    internal fun rawBytesForTest(): ByteArray = key.encoded

    override fun toString(): String = "RoomKey(<redacted>)"

    companion object {
        const val ITERATIONS: Int = 120_000
        const val NONCE_SIZE: Int = 12
        const val TAG_BITS: Int = 128
        private const val TAG_BYTES: Int = TAG_BITS / 8
        private const val TRANSFORM: String = "AES/GCM/NoPadding"
        private const val SALT_VERSION: String = "lanchat-v3"

        private val random = SecureRandom()

        /**
         * 派生房间密钥。salt = roomId ‖ "lanchat-v3"：
         * 同一口令在不同房间得到不同密钥，避免一次泄露拖垮所有房间。
         */
        fun derive(passphrase: CharArray, roomId: ByteArray, iterations: Int = ITERATIONS): RoomKey {
            require(roomId.isNotEmpty()) { "房间标识不能为空" }
            require(iterations > 0) { "迭代次数必须为正" }
            val salt = roomId + SALT_VERSION.toByteArray(StandardCharsets.US_ASCII)
            val derived = Pbkdf2.derive(encodeUtf8(passphrase), salt, iterations, 32)
            val spec = SecretKeySpec(derived, "AES")
            derived.fill(0)
            return RoomKey(spec)
        }

        internal fun fromKeyBytes(bytes: ByteArray): RoomKey {
            require(bytes.size == 32) { "AES-256 需要 32 字节密钥" }
            return RoomKey(SecretKeySpec(bytes.copyOf(), "AES"))
        }

        /** 不落 String 中间态：Java 的 String 无法擦除。 */
        private fun encodeUtf8(chars: CharArray): ByteArray {
            val buffer = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(chars))
            val out = ByteArray(buffer.remaining())
            buffer.get(out)
            return out
        }
    }
}
