package com.lans.chat.core.security

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * PBKDF2-HMAC-SHA256 的纯 JVM 实现。
 *
 * 不用 `SecretKeyFactory("PBKDF2WithHmacSHA256")`：该算法在 Android 上要求 API 26，
 * 而本项目的 minSdk 是 24。自己实现可保证 24+ 行为一致，也便于用已知向量测试。
 */
internal object Pbkdf2 {

    const val HASH_LENGTH = 32

    fun derive(password: ByteArray, salt: ByteArray, iterations: Int, keyLength: Int): ByteArray {
        require(iterations > 0) { "迭代次数必须为正" }
        require(keyLength > 0) { "密钥长度必须为正" }

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password, "HmacSHA256"))

        val blocks = (keyLength + HASH_LENGTH - 1) / HASH_LENGTH
        val output = ByteArray(blocks * HASH_LENGTH)

        for (blockIndex in 1..blocks) {
            mac.update(salt)
            mac.update(
                byteArrayOf(
                    (blockIndex ushr 24).toByte(),
                    (blockIndex ushr 16).toByte(),
                    (blockIndex ushr 8).toByte(),
                    blockIndex.toByte(),
                )
            )
            var u = mac.doFinal()
            val t = u.copyOf()

            repeat(iterations - 1) {
                u = mac.doFinal(u)
                for (i in t.indices) {
                    t[i] = (t[i].toInt() xor u[i].toInt()).toByte()
                }
            }
            t.copyInto(output, (blockIndex - 1) * HASH_LENGTH)
        }
        return output.copyOf(keyLength)
    }
}
