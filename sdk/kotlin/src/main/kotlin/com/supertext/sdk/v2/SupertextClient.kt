package com.supertext.sdk.v2

import com.supertext.sdk.HttpRequestData
import com.supertext.sdk.HttpResponseData
import com.supertext.sdk.JdkHttpTransport
import com.supertext.sdk.Transport
import com.supertext.sdk.v1.ApiKeyCheck
import com.supertext.sdk.v1.HtmlDocument
import com.supertext.sdk.v1.Json
import com.supertext.sdk.v1.Politeness
import com.supertext.sdk.v1.Segment
import com.supertext.sdk.v1.Sleeper
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import com.supertext.sdk.v1.SupertextClient as V1Client

/**
 * Client for the Supertext API v2 (https://api-platform.supertext.com/v1, workspace keys sent as
 * `Bearer st_live_…`): text translation in one request, AI file translation, language detection, human review
 * ("fused"), quotes, the account and webhooks. Calls block: from coroutines, run them on an IO dispatcher.
 * A blank key doesn't throw here: the first request throws `missing_api_key`.
 */
public class SupertextClient @JvmOverloads constructor(
    apiKey: String?,
    baseUrl: String? = LIVE_BASE_URL,
    private val pollInterval: Duration = 2.seconds,
    private val timeout: Duration = 180.seconds,
    private val requestTimeout: Duration = 30.seconds,
    private val maxRetries: Int = 4,
    userAgent: String? = null,
    private val transport: Transport = JdkHttpTransport(),
    private val sleeper: Sleeper = Sleeper { Thread.sleep(it.inWholeMilliseconds) },
    private val nanoTime: () -> Long = System::nanoTime,
    private val wallClock: Clock = Clock.systemUTC(),
) {
    private val apiKey: String = apiKey ?: ""
    private val baseUrl: String = (if (baseUrl.isNullOrBlank()) LIVE_BASE_URL else baseUrl.trim()).let { if (it.endsWith("/")) it else "$it/" }
    private val userAgent: String = if (userAgent.isNullOrBlank()) SDK_USER_AGENT else "$SDK_USER_AGENT ${userAgent.trim()}"

    init {
        require(pollInterval.isPositive()) { "pollInterval must be positive" }
        require(timeout.isPositive()) { "timeout must be positive" }
        require(requestTimeout.isPositive()) { "requestTimeout must be positive" }
        require(maxRetries >= 0) { "maxRetries must not be negative" }
    }

    override fun toString(): String = "SupertextClient(baseUrl=$baseUrl)"

    public companion object {
        /** The live API. */
        public const val LIVE_BASE_URL: String = "https://api-platform.supertext.com/v1/"

        /** Characters per `POST translate/ai/text`: the API's limit. */
        public const val DEFAULT_MAX_TEXT_CHARACTERS: Int = 10_000

        private const val DEFAULT_MAX_FILE_CHARACTERS = 900_000
        private const val SDK_USER_AGENT = "supertext-sdk-kotlin"
        private val BEARER = Regex("^bearer(?:[ \\t\\n\\r\\u000c]+|$)", RegexOption.IGNORE_CASE)
        private val FILENAME_STAR = Regex("filename\\*\\s*=\\s*UTF-8''([^;]+)", RegexOption.IGNORE_CASE)
        private val FILENAME_PLAIN = Regex("filename\\s*=\\s*(?:\"([^\"]*)\"|([^;\\s]+))", RegexOption.IGNORE_CASE)
        private val RANDOM = SecureRandom()
        private val TYPES = mapOf(
            "html" to "text/html",
            "htm" to "text/html",
            "txt" to "text/plain",
            "srt" to "application/x-subrip",
            "pdf" to "application/pdf",
            "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        )

        private fun trimAscii(text: String): String = text.trim(SupertextException::isAsciiSpace)

        /** `Bearer <key>` for a key as pasted (spec/v2/auth-header.json); throws `missing_api_key` for a blank key. */
        @JvmStatic
        public fun authHeader(apiKey: String?): String {
            val key = trimAscii(BEARER.replaceFirst(trimAscii(apiKey ?: ""), ""))
            if (key.isEmpty()) throw SupertextException(ErrorCode.MISSING_API_KEY)
            return "Bearer $key"
        }

        /** SHA-256 (lower-case hex) of the key as [authHeader] sends it; `""` for a blank key. */
        @JvmStatic
        public fun fingerprint(apiKey: String?): String {
            val key = try {
                authHeader(apiKey).removePrefix("Bearer ")
            } catch (e: SupertextException) {
                return ""
            }
            return MessageDigest.getInstance("SHA-256").digest(key.toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }

        /** Splits segments into requests (spec/v2/batching.json). */
        @JvmStatic
        @JvmOverloads
        public fun planRequests(segments: Map<String, Segment>, maxCharacters: Int = DEFAULT_MAX_TEXT_CHARACTERS): List<PlannedRequest> {
            val plain = LinkedHashMap<String, Int>()
            val html = LinkedHashMap<String, Int>()
            val oversized = ArrayList<String>()
            for ((key, segment) in segments) {
                if (trimAscii(segment.text).isEmpty()) continue
                val length = segment.text.codePointCount(0, segment.text.length)
                when {
                    length > maxCharacters -> oversized += key
                    segment.html -> html[key] = length
                    else -> plain[key] = length
                }
            }
            val out = ArrayList<PlannedRequest>()
            fun split(kind: String, lengths: Map<String, Int>, limit: Int) {
                var current = ArrayList<String>()
                var size = 0L
                for ((key, length) in lengths) {
                    if (current.isNotEmpty() && size + length > limit) {
                        out += PlannedRequest(kind, current)
                        current = ArrayList()
                        size = 0
                    }
                    current += key
                    size += length
                }
                if (current.isNotEmpty()) out += PlannedRequest(kind, current)
            }
            split("text", plain, maxCharacters)
            split("html", html, maxCharacters)
            split("file", oversized.associateWith { HtmlDocument.content(segments.getValue(it)).let { c -> c.codePointCount(0, c.length) } }, DEFAULT_MAX_FILE_CHARACTERS)
            return out
        }

        /** The Content-Type for a file name's extension; else `application/octet-stream`. */
        @JvmStatic
        public fun contentTypeFor(fileName: String?): String =
            fileName?.substringAfterLast('.', "")?.lowercase()?.let { TYPES[it] } ?: "application/octet-stream"

        /** The file name of a `Content-Disposition` header (`filename*=UTF-8''…` preferred). */
        @JvmStatic
        public fun fileNameFrom(disposition: String?): String? {
            if (disposition.isNullOrEmpty()) return null
            FILENAME_STAR.find(disposition)?.let { m ->
                try {
                    return URLDecoder.decode(m.groupValues[1].trim().replace("+", "%2B"), "UTF-8")
                } catch (e: IllegalArgumentException) {
                    // fall through to the plain parameter
                }
            }
            val plain = FILENAME_PLAIN.find(disposition) ?: return null
            return plain.groups[1]?.value ?: plain.groups[2]?.value
        }

        /** The key check for a failed `GET account`. */
        @JvmStatic
        public fun keyCheckFromError(error: Throwable, checkedAt: String, fingerprint: String): ApiKeyCheck {
            val e = error as? SupertextException ?: return ApiKeyCheck(ApiKeyCheck.Status.ERROR, checkedAt, null, null, fingerprint)
            val http = e.status
            val status = when {
                e.code == ErrorCode.MISSING_API_KEY -> ApiKeyCheck.Status.MISSING
                http == 401 || http == 403 -> ApiKeyCheck.Status.INVALID
                http == null || http >= 500 -> ApiKeyCheck.Status.UNREACHABLE
                else -> ApiKeyCheck.Status.ERROR
            }
            return ApiKeyCheck(status, checkedAt, http, e.apiErrorCode?.take(100), fingerprint)
        }

        private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }

    // ---- account and features

    /** The workspace and key behind the API key. Cost-free. */
    public fun getAccount(): Account {
        val o = json("GET", "account")
        return Account(text(o, "workspace_id"), text(o, "workspace_name"), text(o, "api_key_name"), text(o, "api_key_prefix"), text(o, "api_key_expires_at"))
    }

    /** The language pairs and their features, optionally filtered. Cost-free. */
    @JvmOverloads
    public fun getFeatures(sourceLang: String? = null, targetLang: String? = null): List<FeatureSupport> {
        val query = listOfNotNull(
            sourceLang?.takeIf { it.isNotEmpty() }?.let { "source_lang=${encode(it)}" },
            targetLang?.takeIf { it.isNotEmpty() }?.let { "target_lang=${encode(it)}" },
        )
        val list = json("GET", if (query.isEmpty()) "features" else "features?" + query.joinToString("&"))["supported_features"] as? List<*>
            ?: return emptyList()
        return list.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            val source = m["source_lang"] as? String ?: return@mapNotNull null
            val target = m["target_lang"] as? String ?: return@mapNotNull null
            FeatureSupport(source, target, strings(m["features"]))
        }
    }

    /** Throws unless the key is accepted (`GET account`). */
    public fun validateApiKey() {
        request("GET", "account")
    }

    /** The automatic key check (spec/v2/api-key-check.json). Never throws (except when interrupted). */
    public fun checkApiKey(): ApiKeyCheck {
        val checkedAt = ApiKeyCheck.isoSeconds(wallClock.instant())
        val fingerprint = fingerprint(apiKey)
        if (fingerprint.isEmpty()) return ApiKeyCheck(ApiKeyCheck.Status.MISSING, checkedAt, null, null, "")
        return try {
            val response = request("GET", "account", timeout = minOf(requestTimeout, ApiKeyCheck.TIMEOUT))
            ApiKeyCheck(ApiKeyCheck.Status.OK, checkedAt, response.status, null, fingerprint)
        } catch (e: RuntimeException) {
            keyCheckFromError(e, checkedAt, fingerprint)
        }
    }

    // ---- text

    /** One `POST translate/ai/text`: the translations in input order. Codes are sent as given. */
    @JvmOverloads
    public fun translateText(
        texts: List<String>,
        targetLang: String,
        sourceLang: String? = null,
        politeness: Politeness = Politeness.DEFAULT,
        glossary: Map<String, String>? = null,
        tagHandling: TagHandling = TagHandling.NONE,
    ): TextTranslation {
        val o = json("POST", "translate/ai/text", jsonBytes(textPayload(texts, targetLang, sourceLang, politeness, glossary, tagHandling)), "application/json")
        val translations = strings(o["translated_text"])
        if (o["translated_text"] !is List<*> || translations.size != texts.size) {
            throw SupertextException(ErrorCode.INCOMPLETE_RESPONSE, detail = "expected ${texts.size} translations")
        }
        return TextTranslation(translations, textOrNull(o, "detected_source_lang"), stringMap(o["enforced_terms"]), textOrNull(o, "request_id"))
    }

    /** What [translateText] would cost (a free dry run). */
    @JvmOverloads
    public fun quoteText(
        texts: List<String>,
        targetLang: String,
        sourceLang: String? = null,
        politeness: Politeness = Politeness.DEFAULT,
        glossary: Map<String, String>? = null,
        tagHandling: TagHandling = TagHandling.NONE,
    ): Quote = quote(json("POST", "translate/ai/text/quote", jsonBytes(textPayload(texts, targetLang, sourceLang, politeness, glossary, tagHandling)), "application/json"))

    /**
     * Translates keyed texts (spec/v2/batching.json): the same keys in input order, blanks unchanged. Up to
     * [maxCharacters] per request; a longer segment goes through an HTML file.
     */
    @JvmOverloads
    public fun translateTexts(
        segments: Map<String, Segment>,
        targetLang: String,
        sourceLang: String? = null,
        politeness: Politeness = Politeness.DEFAULT,
        glossary: Map<String, String>? = null,
        maxCharacters: Int = DEFAULT_MAX_TEXT_CHARACTERS,
    ): Map<String, String> {
        required(targetLang)
        val result = LinkedHashMap<String, String>()
        for ((key, segment) in segments) result[key] = segment.text
        for (planned in planRequests(segments, maxCharacters)) {
            val batch = planned.keys.map { segments.getValue(it) }
            if (planned.kind == "file") {
                val parsed = HtmlDocument.parse(translateHtml(HtmlDocument.build(batch), targetLang, sourceLang, politeness, glossary), batch)
                val missing = planned.keys.filterIndexed { i, _ -> parsed[i] == null }
                if (missing.isNotEmpty()) throw SupertextException(ErrorCode.INCOMPLETE_RESPONSE, detail = "missing: " + missing.joinToString(", "))
                planned.keys.forEachIndexed { i, key -> result[key] = parsed[i]!! }
            } else {
                val answer = translateText(batch.map { it.text }, targetLang, sourceLang, politeness, glossary,
                    if (planned.kind == "html") TagHandling.HTML else TagHandling.NONE)
                planned.keys.forEachIndexed { i, key -> result[key] = answer.translations[i] }
            }
        }
        return result
    }

    // ---- AI file translation

    /** Uploads a document for AI translation; returns the file id. */
    @JvmOverloads
    public fun submitFile(
        content: ByteArray,
        fileName: String,
        targetLang: String,
        sourceLang: String? = null,
        politeness: Politeness = Politeness.DEFAULT,
        glossary: Map<String, String>? = null,
        useOcr: Boolean? = null,
    ): String {
        val form = fileForm(content, fileName, targetLang, sourceLang, politeness, glossary, useOcr)
        return textOrNull(json("POST", "translate/ai/file", form.first, form.second), "file_id")
            ?: throw SupertextException(ErrorCode.INCOMPLETE_RESPONSE, detail = "no file_id")
    }

    /** The status of an AI file translation. */
    public fun getFileStatus(fileId: String): FileStatus {
        val o = json("GET", "translate/ai/file/${encode(fileId)}/status")
        return FileStatus(text(o, "status"), textOrNull(o, "error"), intOrNull(o["estimated_duration_left_in_seconds"]), textOrNull(o, "detected_source_lang"))
    }

    /** Polls until `done`; throws `translation_error`, `file_deleted` or `timeout`. */
    public fun waitForFile(fileId: String): FileStatus {
        val start = nanoTime()
        while (true) {
            val status = getFileStatus(fileId)
            if (status.status == "done") return status
            SupertextException.forStatusValue("file", status.status, status.error)?.let { throw it }
            if ((nanoTime() - start).nanoseconds + pollInterval > timeout) throw SupertextException(ErrorCode.TIMEOUT)
            sleeper.sleep(pollInterval)
        }
    }

    /** The translated document, or `null` while it isn't ready (HTTP 202). Available for 24 hours. */
    public fun downloadFile(fileId: String): DownloadedFile? = download(request("GET", "translate/ai/file/${encode(fileId)}/translation"))

    /** Deletes the document and its translation. Never throws (except when interrupted). */
    public fun deleteFile(fileId: String) {
        try {
            request("DELETE", "translate/ai/file/${encode(fileId)}")
        } catch (e: SupertextException) {
            // Best effort: files expire after 24 hours anyway.
        }
    }

    /** Upload, wait, download, and always delete. */
    @JvmOverloads
    public fun translateFile(
        content: ByteArray,
        fileName: String,
        targetLang: String,
        sourceLang: String? = null,
        politeness: Politeness = Politeness.DEFAULT,
        glossary: Map<String, String>? = null,
        useOcr: Boolean? = null,
    ): DownloadedFile {
        val fileId = submitFile(content, fileName, targetLang, sourceLang, politeness, glossary, useOcr)
        try {
            waitForFile(fileId)
            val file = downloadFile(fileId)
            if (file == null || file.content.isEmpty()) throw SupertextException(ErrorCode.INCOMPLETE_RESPONSE, detail = "empty document")
            return file
        } finally {
            deleteFile(fileId)
        }
    }

    /** One HTML document through the file endpoint (as `content.html`). */
    @JvmOverloads
    public fun translateHtml(
        html: String,
        targetLang: String,
        sourceLang: String? = null,
        politeness: Politeness = Politeness.DEFAULT,
        glossary: Map<String, String>? = null,
    ): String = String(translateFile(html.toByteArray(StandardCharsets.UTF_8), "content.html", targetLang, sourceLang, politeness, glossary).content, StandardCharsets.UTF_8)

    /** What translating a document would cost. */
    @JvmOverloads
    public fun quoteFile(
        content: ByteArray,
        fileName: String,
        targetLang: String,
        sourceLang: String? = null,
        politeness: Politeness = Politeness.DEFAULT,
        glossary: Map<String, String>? = null,
        useOcr: Boolean? = null,
    ): Quote {
        val form = fileForm(content, fileName, targetLang, sourceLang, politeness, glossary, useOcr)
        return quote(json("POST", "translate/ai/file/quote", form.first, form.second))
    }

    // ---- language detection

    /** The language of a text (the first 500 characters are read). Empty when none was found. */
    public fun detectLanguage(text: String): List<DetectedLanguage> =
        detected(json("POST", "detect-languages/text", jsonBytes(mapOf("text" to text)), "application/json"))

    /** What a detection would cost. */
    public fun quoteDetection(text: String): Quote =
        quote(json("POST", "detect-languages/text/quote", jsonBytes(mapOf("text" to text)), "application/json"))

    /** The language of a document. */
    public fun detectFileLanguage(content: ByteArray, fileName: String): List<DetectedLanguage> {
        val form = multipart(emptyList(), content, fileName)
        return detected(json("POST", "detect-languages/file", form.first, form.second))
    }

    /** What detecting a document's language would cost. */
    public fun quoteFileDetection(content: ByteArray, fileName: String): Quote {
        val form = multipart(emptyList(), content, fileName)
        return quote(json("POST", "detect-languages/file/quote", form.first, form.second))
    }

    // ---- human review ("fused")

    /** Orders a reviewed translation of a text; the source language is required. Charged when accepted. */
    @JvmOverloads
    public fun orderFusedText(
        text: String,
        sourceLang: String,
        targetLang: String,
        politeness: Politeness = Politeness.DEFAULT,
        briefing: String? = null,
        idempotencyKey: String? = null,
    ): FusedOrder {
        val extra = if (idempotencyKey.isNullOrEmpty()) emptyMap() else mapOf("Idempotency-Key" to idempotencyKey)
        return fusedOrder(json("POST", "translate/fused/text", jsonBytes(fusedPayload(text, sourceLang, targetLang, politeness, briefing)), "application/json", extra))
    }

    /** The status of a human-review text order. */
    public fun getFusedTextStatus(translationId: String): FusedStatus = fusedStatus(json("GET", "translate/fused/text/${encode(translationId)}/status"))

    /** The reviewed text, or `null` while it isn't delivered yet (HTTP 202). */
    public fun getFusedText(translationId: String): String? {
        val response = request("GET", "translate/fused/text/${encode(translationId)}/translation")
        if (response.status == 202) return null
        return parseObject(response.body)["translated_text"] as? String
            ?: throw SupertextException(ErrorCode.INCOMPLETE_RESPONSE, detail = "no translated_text")
    }

    /** What a human-review text order would cost and how long it would take. */
    @JvmOverloads
    public fun quoteFusedText(text: String, sourceLang: String, targetLang: String, politeness: Politeness = Politeness.DEFAULT, briefing: String? = null): FusedQuote =
        fusedQuote(json("POST", "translate/fused/text/quote", jsonBytes(fusedPayload(text, sourceLang, targetLang, politeness, briefing)), "application/json"))

    /** Orders a reviewed translation of a document; it comes back in its own format (HTML as HTML), a PDF as DOCX. */
    @JvmOverloads
    public fun orderFusedFile(
        content: ByteArray,
        fileName: String,
        sourceLang: String,
        targetLang: String,
        politeness: Politeness = Politeness.DEFAULT,
        briefing: String? = null,
        useOcr: Boolean? = null,
    ): FusedOrder {
        val form = fusedForm(content, fileName, sourceLang, targetLang, politeness, briefing, useOcr)
        return fusedOrder(json("POST", "translate/fused/file", form.first, form.second))
    }

    /** The status of a human-review document order. */
    public fun getFusedFileStatus(translationId: String): FusedStatus = fusedStatus(json("GET", "translate/fused/file/${encode(translationId)}/status"))

    /** The reviewed document, or `null` until a reviewer delivers (HTTP 202). */
    public fun downloadFusedFile(translationId: String): DownloadedFile? = download(request("GET", "translate/fused/file/${encode(translationId)}/translation"))

    /** What a human-review document order would cost and how long it would take. */
    @JvmOverloads
    public fun quoteFusedFile(
        content: ByteArray,
        fileName: String,
        sourceLang: String,
        targetLang: String,
        politeness: Politeness = Politeness.DEFAULT,
        briefing: String? = null,
        useOcr: Boolean? = null,
    ): FusedQuote {
        val form = fusedForm(content, fileName, sourceLang, targetLang, politeness, briefing, useOcr)
        return fusedQuote(json("POST", "translate/fused/file/quote", form.first, form.second))
    }

    // ---- webhooks

    /** This key's webhooks. */
    public fun listWebhooks(): List<Webhook> = (json("GET", "webhooks")["items"] as? List<*>)?.map { webhook(it as? Map<*, *> ?: emptyMap<Any, Any>(), false) } ?: emptyList()

    /** Registers a webhook; the result's secret is shown only once: store it. */
    @JvmOverloads
    public fun createWebhook(url: String, eventTypes: List<String>, description: String? = null): Webhook {
        val body = linkedMapOf<String, Any?>("url" to url, "event_types" to eventTypes)
        if (description != null) body["description"] = description
        return webhook(json("POST", "webhooks", jsonBytes(body), "application/json"), true)
    }

    /** One webhook. */
    public fun getWebhook(webhookId: String): Webhook = webhook(json("GET", "webhooks/${encode(webhookId)}"), false)

    /** Changes only the fields given (`null`: unchanged); [clearDescription] sends description null. */
    @JvmOverloads
    public fun updateWebhook(
        webhookId: String,
        url: String? = null,
        eventTypes: List<String>? = null,
        description: String? = null,
        enabled: Boolean? = null,
        clearDescription: Boolean = false,
    ): Webhook {
        val body = linkedMapOf<String, Any?>()
        if (url != null) body["url"] = url
        if (eventTypes != null) body["event_types"] = eventTypes
        if (description != null || clearDescription) body["description"] = description
        if (enabled != null) body["enabled"] = enabled
        return webhook(json("PATCH", "webhooks/${encode(webhookId)}", jsonBytes(body), "application/json"), false)
    }

    /** Deletes a webhook. */
    public fun deleteWebhook(webhookId: String) {
        request("DELETE", "webhooks/${encode(webhookId)}")
    }

    /** Sends a test event (at most one per 5 seconds). */
    public fun testWebhook(webhookId: String): WebhookTestResult {
        val o = json("POST", "webhooks/${encode(webhookId)}/test")
        return WebhookTestResult(o["delivered"] == true, intOrNull(o["status_code"]), textOrNull(o, "error"), intOrNull(o["duration_ms"]) ?: 0)
    }

    // ---- HTTP

    private fun json(method: String, path: String, body: ByteArray? = null, contentType: String? = null, extra: Map<String, String> = emptyMap()): Map<*, *> =
        parseObject(request(method, path, body, contentType, requestTimeout, extra).body)

    private fun request(
        method: String,
        path: String,
        body: ByteArray? = null,
        contentType: String? = null,
        timeout: Duration = requestTimeout,
        extra: Map<String, String> = emptyMap(),
    ): HttpResponseData {
        val authorization = authHeader(apiKey)
        val key = authorization.removePrefix("Bearer ")
        val headers = LinkedHashMap(extra)
        headers["Authorization"] = authorization
        headers["Accept"] = "application/json, application/problem+json"
        headers["User-Agent"] = userAgent
        if (contentType != null) headers["Content-Type"] = contentType
        val request = HttpRequestData(method, URI.create(baseUrl + path), headers, body, timeout)
        var attempt = 0
        while (true) {
            val response = try {
                transport.send(request)
            } catch (e: IOException) {
                val message = e.message ?: e.javaClass.simpleName
                val detail = message.replace(key, "***")
                throw SupertextException(ErrorCode.TRANSPORT_ERROR, detail = detail, cause = if (detail == message) e else null)
            }
            val status = response.status
            if (status in 200..299) return response
            if (status == 429 && attempt < maxRetries) {
                sleeper.sleep(V1Client.retryDelayMs(attempt, response.header("Retry-After")).milliseconds)
                attempt++
                continue
            }
            throw SupertextException.forResponse(status, response.body.replace(key, "***"))
        }
    }

    // ---- payloads

    private fun required(code: String?): String = trimAscii(code ?: "").ifEmpty { throw SupertextException(ErrorCode.UNSUPPORTED_LANGUAGE) }

    private fun politenessValue(politeness: Politeness): String? = when (politeness) {
        Politeness.MORE -> "more"
        Politeness.LESS -> "less"
        else -> null
    }

    private fun textPayload(
        texts: List<String>,
        targetLang: String,
        sourceLang: String?,
        politeness: Politeness,
        glossary: Map<String, String>?,
        tagHandling: TagHandling,
    ): Map<String, Any?> {
        val body = linkedMapOf<String, Any?>("text" to texts.toList(), "target_lang" to required(targetLang))
        trimAscii(sourceLang ?: "").takeIf { it.isNotEmpty() }?.let { body["source_lang"] = it }
        politenessValue(politeness)?.let { body["politeness"] = it }
        if (!glossary.isNullOrEmpty()) body["glossary"] = LinkedHashMap(glossary)
        if (tagHandling != TagHandling.NONE) body["tag_handling"] = tagHandling.value
        return body
    }

    private fun fileForm(
        content: ByteArray,
        fileName: String,
        targetLang: String,
        sourceLang: String?,
        politeness: Politeness,
        glossary: Map<String, String>?,
        useOcr: Boolean?,
    ): Pair<ByteArray, String> {
        val fields = arrayListOf("target_lang" to required(targetLang))
        trimAscii(sourceLang ?: "").takeIf { it.isNotEmpty() }?.let { fields += "source_lang" to it }
        politenessValue(politeness)?.let { fields += "politeness" to it }
        if (!glossary.isNullOrEmpty()) fields += "glossary" to Json.write(LinkedHashMap(glossary))
        if (useOcr != null) fields += "use_ocr" to useOcr.toString()
        return multipart(fields, content, fileName)
    }

    private fun fusedPayload(text: String, sourceLang: String, targetLang: String, politeness: Politeness, briefing: String?): Map<String, Any?> {
        val body = linkedMapOf<String, Any?>("text" to text, "source_lang" to required(sourceLang), "target_lang" to required(targetLang))
        politenessValue(politeness)?.let { body["politeness"] = it }
        if (!briefing.isNullOrEmpty()) body["briefing"] = briefing
        return body
    }

    private fun fusedForm(
        content: ByteArray,
        fileName: String,
        sourceLang: String,
        targetLang: String,
        politeness: Politeness,
        briefing: String?,
        useOcr: Boolean?,
    ): Pair<ByteArray, String> {
        val fields = arrayListOf("target_lang" to required(targetLang), "source_lang" to required(sourceLang))
        politenessValue(politeness)?.let { fields += "politeness" to it }
        if (!briefing.isNullOrEmpty()) fields += "briefing" to briefing
        if (useOcr != null) fields += "use_ocr" to useOcr.toString()
        return multipart(fields, content, fileName)
    }

    private fun jsonBytes(value: Any?): ByteArray = Json.write(value).toByteArray(StandardCharsets.UTF_8)

    private fun multipart(fields: List<Pair<String, String>>, content: ByteArray, fileName: String): Pair<ByteArray, String> {
        val random = ByteArray(12).also { RANDOM.nextBytes(it) }
        val boundary = "----supertext-" + random.joinToString("") { "%02x".format(it) }
        val out = ByteArrayOutputStream()
        val head = StringBuilder()
        for ((name, value) in fields) head.append("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
        val safe = fileName.replace(Regex("[\"\\r\\n\\\\]"), "_")
        head.append("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$safe\"\r\nContent-Type: ${contentTypeFor(fileName)}\r\n\r\n")
        out.write(head.toString().toByteArray(StandardCharsets.UTF_8))
        out.write(content)
        out.write("\r\n--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8))
        return out.toByteArray() to "multipart/form-data; boundary=$boundary"
    }

    // ---- answers

    private fun parseObject(body: String): Map<*, *> = try {
        Json.parse(body) as? Map<*, *> ?: emptyMap<Any, Any>()
    } catch (e: IllegalArgumentException) {
        emptyMap<Any, Any>()
    }

    private fun text(o: Map<*, *>, name: String): String = o[name] as? String ?: ""

    private fun textOrNull(o: Map<*, *>, name: String): String? = (o[name] as? String)?.ifEmpty { null }

    private fun intOrNull(v: Any?): Int? {
        val d = (v as? Number)?.toDouble() ?: return null
        return if (d == Math.rint(d) && kotlin.math.abs(d) <= Int.MAX_VALUE) d.toInt() else null
    }

    private fun strings(v: Any?): List<String> = (v as? List<*>)?.filterIsInstance<String>() ?: emptyList()

    private fun stringMap(v: Any?): Map<String, String>? =
        (v as? Map<*, *>)?.entries?.filter { it.value is String }?.associate { it.key.toString() to it.value as String }

    private fun prices(v: Any?): Map<String, Double> =
        (v as? Map<*, *>)?.entries?.filter { it.value is Number }?.associate { it.key.toString() to (it.value as Number).toDouble() } ?: emptyMap()

    private fun quote(o: Map<*, *>): Quote = Quote(intOrNull(o["character_count"]) ?: 0, prices(o["prices"]))

    private fun detected(o: Map<*, *>): List<DetectedLanguage> = (o["detected_languages"] as? List<*>)?.mapNotNull { item ->
        val d = item as? Map<*, *> ?: return@mapNotNull null
        val code = d["lang_code"] as? String ?: return@mapNotNull null
        DetectedLanguage(code, (d["confidence"] as? Number)?.toDouble(), d["supports_translation"] == true)
    } ?: emptyList()

    private fun fusedOrder(o: Map<*, *>): FusedOrder = FusedOrder(
        textOrNull(o, "translation_id") ?: throw SupertextException(ErrorCode.INCOMPLETE_RESPONSE, detail = "no translation_id"),
        o["briefing_applied"] == true,
        text(o, "service_label"),
        textOrNull(o, "request_id"),
    )

    private fun fusedStatus(o: Map<*, *>): FusedStatus =
        FusedStatus(text(o, "status"), textOrNull(o, "detected_source_lang"), intOrNull(o["estimated_duration_left_in_seconds"]) ?: 0, textOrNull(o, "error"))

    private fun fusedQuote(o: Map<*, *>): FusedQuote = FusedQuote(
        prices(o["prices"]),
        intOrNull(o["estimated_duration_in_seconds"]) ?: 0,
        intOrNull(o["word_count"]) ?: 0,
        intOrNull(o["character_count"]),
        o["briefing_applied"] == true,
        text(o, "service_label"),
    )

    private fun webhook(o: Map<*, *>, withSecret: Boolean): Webhook = Webhook(
        text(o, "id"), text(o, "url"), strings(o["event_types"]), textOrNull(o, "description"), text(o, "status"), textOrNull(o, "disabled_reason"),
        text(o, "created_at"), textOrNull(o, "last_delivery_at"), textOrNull(o, "last_failure_at"), textOrNull(o, "last_failure_reason"),
        intOrNull(o["consecutive_failures"]) ?: 0, if (withSecret) text(o, "secret") else null,
    )

    private fun download(response: HttpResponseData): DownloadedFile? =
        if (response.status == 202) null else DownloadedFile(response.bodyBytes, fileNameFrom(response.header("Content-Disposition")))
}
