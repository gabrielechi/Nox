package com.gabrielechi.nox.core.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Small byte helpers shared by the crypto code. Little-endian integers, as BitConverter on x86/ARM in .NET. */
object Bytes {
    val random: SecureRandom by lazy { SecureRandom() }

    fun random(length: Int): ByteArray = ByteArray(length).also { random.nextBytes(it) }

    fun concat(vararg parts: ByteArray): ByteArray {
        val result = ByteArray(parts.sumOf { it.size })
        var offset = 0
        for (part in parts) {
            part.copyInto(result, offset)
            offset += part.size
        }
        return result
    }

    fun int32Le(value: Int): ByteArray = byteArrayOf(
        value.toByte(), (value ushr 8).toByte(), (value ushr 16).toByte(), (value ushr 24).toByte()
    )

    fun int64Le(value: Long): ByteArray = ByteArray(8) { index -> (value ushr (8 * index)).toByte() }

    fun readInt32Le(bytes: ByteArray, offset: Int = 0): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        parts.forEach(digest::update)
        return digest.digest()
    }

    /** Constant-time comparison. */
    fun equal(a: ByteArray?, b: ByteArray?): Boolean =
        a != null && b != null && MessageDigest.isEqual(a, b)

    fun wipe(vararg secrets: ByteArray?) {
        for (secret in secrets) secret?.fill(0)
    }

    fun toHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            append(HEX[value ushr 4]).append(HEX[value and 0x0F])
        }
    }

    fun fromHex(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Odd hex length" }
        return ByteArray(hex.length / 2) { index -> hex.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }

    fun toBase64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    fun fromBase64(text: String): ByteArray = Base64.getDecoder().decode(text)

    private const val HEX = "0123456789ABCDEF"
}

/** Lowercase hex, handy in tests and logs of public values only. */
fun ByteArray.hex(): String = Bytes.toHex(this).lowercase()
