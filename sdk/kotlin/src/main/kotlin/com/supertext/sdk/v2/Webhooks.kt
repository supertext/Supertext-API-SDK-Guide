package com.supertext.sdk.v2

import com.supertext.sdk.v1.Json
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Verifies webhook requests the Standard Webhooks way (spec/v2/webhooks.json). */
public object Webhooks {
    /** How far a webhook's timestamp may be from now, either way. */
    public const val TOLERANCE_SECONDS: Long = 300

    private val DIGITS = Regex("[0-9]{1,18}")

    /**
     * The verified event; throws [ErrorCode.INVALID_WEBHOOK] otherwise. Pass the raw body exactly as received,
     * before any JSON parsing; header names in any case.
     */
    @JvmStatic
    @JvmOverloads
    public fun verify(secret: String?, headers: Map<String, String>, rawBody: String, now: Instant = Instant.now()): WebhookEvent {
        val s = secret ?: ""
        val encoded = if (s.startsWith("whsec_")) s.substring(6) else s
        val key = try {
            if (encoded.length % 4 == 0) Base64.getDecoder().decode(encoded) else ByteArray(0)
        } catch (e: IllegalArgumentException) {
            throw invalid()
        }
        if (key.isEmpty()) throw invalid()
        fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        val id = header("webhook-id")
        val timestamp = header("webhook-timestamp")
        val signatures = header("webhook-signature")
        if (id.isNullOrEmpty() || timestamp == null || signatures == null || !DIGITS.matches(timestamp)) throw invalid()
        if (kotlin.math.abs(now.epochSecond - timestamp.toLong()) > TOLERANCE_SECONDS) throw invalid()
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        val expected = Base64.getEncoder().encode(mac.doFinal("$id.$timestamp.$rawBody".toByteArray(StandardCharsets.UTF_8)))
        val matched = signatures.split(' ').any { entry ->
            val comma = entry.indexOf(',')
            comma > 0 && entry.substring(0, comma) == "v1" &&
                MessageDigest.isEqual(entry.substring(comma + 1).toByteArray(StandardCharsets.US_ASCII), expected)
        }
        if (!matched) throw invalid()
        val event = try {
            Json.parse(rawBody) as? Map<*, *>
        } catch (e: IllegalArgumentException) {
            null
        } ?: throw invalid()
        val type = event["type"] as? String ?: throw invalid()
        val time = event["timestamp"] as? String ?: throw invalid()
        val data = (event["data"] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value } ?: emptyMap()
        return WebhookEvent(id, type, time, data)
    }

    private fun invalid(): SupertextException = SupertextException(ErrorCode.INVALID_WEBHOOK)
}
