package com.supertext.sdk.v2

/** How inline markup in texts is handled. */
public enum class TagHandling(
    /** The API value. */
    public val value: String,
) {
    /** Plain text. */
    NONE("none"),

    /** XML, parsed strictly. */
    XML("xml"),

    /** HTML, malformed markup tolerated. */
    HTML("html"),
}

/** The answer of `POST translate/ai/text`: one translation per input text, same order. */
public data class TextTranslation(
    val translations: List<String>,
    val detectedSourceLang: String?,
    /** Glossary terms applied; `null` when no glossary was sent. */
    val enforcedTerms: Map<String, String>?,
    val requestId: String?,
)

/** What a request would cost; prices keyed by lower-case currency code, not rounded to the cent. */
public data class Quote(val characterCount: Int, val prices: Map<String, Double>)

/** Status of an AI file translation: `translating`, `done`, `error`, `deleted`. */
public data class FileStatus(val status: String, val error: String?, val estimatedSecondsLeft: Int?, val detectedSourceLang: String?)

/** A downloaded document; the file name comes from `Content-Disposition` when present. */
public class DownloadedFile(content: ByteArray, public val fileName: String?) {
    private val bytes = content.copyOf()

    /** The document. */
    public val content: ByteArray get() = bytes.copyOf()

    override fun equals(other: Any?): Boolean = other is DownloadedFile && bytes.contentEquals(other.bytes) && fileName == other.fileName

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + (fileName?.hashCode() ?: 0)

    override fun toString(): String = "DownloadedFile(fileName=$fileName, ${bytes.size} bytes)"
}

/** A language the detection found. */
public data class DetectedLanguage(val langCode: String, val confidence: Double?, val supportsTranslation: Boolean)

/** The workspace and key behind the API key. */
public data class Account(
    val workspaceId: String,
    val workspaceName: String,
    val apiKeyName: String,
    val apiKeyPrefix: String,
    val apiKeyExpiresAt: String,
)

/** One language pair from `GET features` (`supports_politeness`, `supports_glossary`, `supports_fused_translation`). */
public data class FeatureSupport(val sourceLang: String, val targetLang: String, val features: List<String>)

/** An accepted human-review order: [briefingApplied] Optimisation (true) or Verification; the label is for display. */
public data class FusedOrder(val translationId: String, val briefingApplied: Boolean, val serviceLabel: String, val requestId: String?)

/** Status of a human-review order: `in_progress`, `completed`, `failed`. Negative seconds: the promised time has passed. */
public data class FusedStatus(val status: String, val detectedSourceLang: String?, val estimatedSecondsLeft: Int, val error: String?)

/** What a human-review order would cost and how long it would take; [characterCount] for files only. */
public data class FusedQuote(
    val prices: Map<String, Double>,
    val estimatedDurationSeconds: Int,
    val wordCount: Int,
    val characterCount: Int?,
    val briefingApplied: Boolean,
    val serviceLabel: String,
)

/** A registered webhook. [secret] (`whsec_…`) only on the result of `createWebhook`, shown once. */
public data class Webhook(
    val id: String,
    val url: String,
    val eventTypes: List<String>,
    val description: String?,
    val status: String,
    val disabledReason: String?,
    val createdAt: String,
    val lastDeliveryAt: String?,
    val lastFailureAt: String?,
    val lastFailureReason: String?,
    val consecutiveFailures: Int,
    val secret: String? = null,
) {
    /** Keeps the secret out of logs. */
    override fun toString(): String = "Webhook(id=$id, url=$url, status=$status)"
}

/** The answer of a test event. */
public data class WebhookTestResult(val delivered: Boolean, val statusCode: Int?, val error: String?, val durationMs: Int)

/** A verified webhook event. [id] is the `webhook-id` header: de-duplicate on it. */
public data class WebhookEvent(val id: String, val type: String, val timestamp: String, val data: Map<String, Any?>)

/** One request of `translateTexts`: kind `text`, `html` or `file`. */
public data class PlannedRequest(val kind: String, val keys: List<String>)
