package com.example.httpclient

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Мост криптографических функций для JavaScript-скриптов (< {% ... %} и > {% ... %}) в Mozilla Rhino.
 * Поддерживает sha256, sha512, md5, hmacSha256, hmacSha512 с выводом в hex, base64 и base64url,
 * а также fluent-цепочки JetBrains HTTP Client (.update(...).digest().toHex() / .toBase64()).
 */
class HttpScriptCryptoBridge {

    private val secureRandom = SecureRandom()

    val hmac = HmacNamespace()

    // ==================== SHA-256 ====================

    fun sha256(): HashBuilder = HashBuilder("SHA-256")

    fun sha256(data: String): DigestOutput = HashBuilder("SHA-256").update(data).digest()

    // ==================== SHA-512 ====================

    fun sha512(): HashBuilder = HashBuilder("SHA-512")

    fun sha512(data: String): DigestOutput = HashBuilder("SHA-512").update(data).digest()

    // ==================== MD5 ====================

    fun md5(): HashBuilder = HashBuilder("MD5")

    fun md5(data: String): DigestOutput = HashBuilder("MD5").update(data).digest()

    // ==================== SHA-1 (для совместимости с legacy webhook-подписями) ====================

    fun sha1(): HashBuilder = HashBuilder("SHA-1")

    fun sha1(data: String): DigestOutput = HashBuilder("SHA-1").update(data).digest()

    // ==================== HMAC-SHA256 / HMAC-SHA512 / HMAC-MD5 ====================

    fun hmacSha256(secret: String): HmacBuilder =
        HmacBuilder("HmacSHA256").withTextSecret(secret)

    fun hmacSha256(secret: String, data: String): DigestOutput =
        HmacBuilder("HmacSHA256").withTextSecret(secret).update(data).digest()

    fun hmacSha512(secret: String): HmacBuilder =
        HmacBuilder("HmacSHA512").withTextSecret(secret)

    fun hmacSha512(secret: String, data: String): DigestOutput =
        HmacBuilder("HmacSHA512").withTextSecret(secret).update(data).digest()

    fun hmacMd5(secret: String): HmacBuilder =
        HmacBuilder("HmacMD5").withTextSecret(secret)

    fun hmacMd5(secret: String, data: String): DigestOutput =
        HmacBuilder("HmacMD5").withTextSecret(secret).update(data).digest()

    // ==================== Вспомогательные утилиты ====================

    fun randomUUID(): String = UUID.randomUUID().toString()

    fun randomBytes(length: Int): DigestOutput {
        val safeLen = length.coerceIn(1, 4096)
        val buf = ByteArray(safeLen)
        secureRandom.nextBytes(buf)
        return DigestOutput(buf)
    }

    fun toBase64(text: String): String =
        Base64.getEncoder().encodeToString(text.toByteArray(StandardCharsets.UTF_8))

    fun fromBase64(base64Text: String): String =
        String(Base64.getDecoder().decode(base64Text.trim()), StandardCharsets.UTF_8)

    fun toHex(text: String): String =
        DigestOutput(text.toByteArray(StandardCharsets.UTF_8)).toHex()

    // ==================== Вложенные билдеры ====================

    inner class HmacNamespace {
        fun sha256(): HmacBuilder = HmacBuilder("HmacSHA256")
        fun sha512(): HmacBuilder = HmacBuilder("HmacSHA512")
        fun md5(): HmacBuilder = HmacBuilder("HmacMD5")
        fun sha1(): HmacBuilder = HmacBuilder("HmacSHA1")
    }

    class HashBuilder(algorithm: String) {
        private val messageDigest: MessageDigest = MessageDigest.getInstance(algorithm)

        fun update(text: String): HashBuilder {
            messageDigest.update(text.toByteArray(StandardCharsets.UTF_8))
            return this
        }

        fun updateBytes(bytes: ByteArray): HashBuilder {
            messageDigest.update(bytes)
            return this
        }

        fun digest(): DigestOutput = DigestOutput(messageDigest.digest())
    }

    class HmacBuilder(private val jcaAlgorithm: String) {
        private var secretBytes: ByteArray? = null
        private val chunks = mutableListOf<ByteArray>()

        fun withTextSecret(secret: String): HmacBuilder {
            secretBytes = secret.toByteArray(StandardCharsets.UTF_8)
            return this
        }

        fun withBase64Secret(base64Secret: String): HmacBuilder {
            secretBytes = Base64.getDecoder().decode(base64Secret.trim())
            return this
        }

        fun withHexSecret(hexSecret: String): HmacBuilder {
            val clean = hexSecret.trim()
            require(clean.length % 2 == 0) { "Hex secret must have an even number of characters" }
            secretBytes = ByteArray(clean.length / 2) { idx ->
                clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
            }
            return this
        }

        fun update(text: String): HmacBuilder {
            chunks.add(text.toByteArray(StandardCharsets.UTF_8))
            return this
        }

        fun digest(): DigestOutput {
            val key = secretBytes
                ?: throw IllegalStateException("HMAC secret is not set. Call withTextSecret(...), withBase64Secret(...), or pass secret directly.")
            val mac = Mac.getInstance(jcaAlgorithm)
            mac.init(SecretKeySpec(key, jcaAlgorithm))
            for (chunk in chunks) {
                mac.update(chunk)
            }
            return DigestOutput(mac.doFinal())
        }
    }

    class DigestOutput(private val rawBytes: ByteArray) {

        fun toHex(): String = buildString(rawBytes.size * 2) {
            for (b in rawBytes) {
                val v = b.toInt() and 0xFF
                append(HEX_CHARS[v ushr 4])
                append(HEX_CHARS[v and 0x0F])
            }
        }

        fun toUpperHex(): String = toHex().uppercase()

        fun toBase64(): String = Base64.getEncoder().encodeToString(rawBytes)

        fun toBase64Url(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(rawBytes)

        fun bytes(): ByteArray = rawBytes.copyOf()

        override fun toString(): String = toHex()

        companion object {
            private val HEX_CHARS = "0123456789abcdef".toCharArray()
        }
    }
}
