package com.docuvault.service.slack

import java.security.MessageDigest
import java.time.Instant
import java.util.HexFormat
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * Slack signs every request it sends with the app's signing secret:
 * `v0=` + HMAC-SHA256 over `v0:{timestamp}:{raw body}`. A request older than five
 * minutes is refused so a captured one cannot be replayed.
 */
object SlackSignature {
    private const val MAX_AGE_SECONDS = 300L

    fun isValid(
        secret: String,
        timestamp: String?,
        body: ByteArray,
        signature: String?,
        now: Long = Instant.now().epochSecond
    ): Boolean {
        if (secret.isBlank() || timestamp == null || signature == null) return false
        val sentAt = timestamp.toLongOrNull() ?: return false
        if (abs(now - sentAt) > MAX_AGE_SECONDS) return false
        return MessageDigest.isEqual(sign(secret, timestamp, body).toByteArray(), signature.toByteArray())
    }

    fun sign(secret: String, timestamp: String, body: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        mac.update("v0:$timestamp:".toByteArray())
        return "v0=" + HexFormat.of().formatHex(mac.doFinal(body))
    }
}
