package com.supertext.sdk.v2

import com.supertext.sdk.v1.Json

/** The error codes of the v2 client: fixed strings shared by all Supertext SDKs (spec/v2/errors.json). */
public enum class ErrorCode(
    /** The shared string, e.g. `insufficient_credit`. */
    public val value: String,
    /** An English message. */
    public val message: String,
) {
    /** No key configured; nothing was sent. */
    MISSING_API_KEY("missing_api_key", "No Supertext API key is configured."),

    /** HTTP 401/403. */
    AUTHENTICATION_FAILURE("authentication_failure", "Supertext rejected the API key. Please check it."),

    /** HTTP 402: the credit balance doesn't cover the request. */
    INSUFFICIENT_CREDIT("insufficient_credit", "The Supertext credit balance does not cover this request. Please top up."),

    /** HTTP 422: validation, e.g. a language the API doesn't offer. */
    INVALID_REQUEST("invalid_request", "Supertext rejected the request."),

    /** A blank language code; nothing was sent. */
    UNSUPPORTED_LANGUAGE("unsupported_language", "This language has no Supertext language code. Map it to a Supertext language."),

    /** HTTP 404. */
    NOT_FOUND("not_found", "Not found at Supertext (expired or already deleted)."),

    /** HTTP 409, e.g. webhook_limit_reached. */
    CONFLICT("conflict", "Supertext refused the change."),

    /** HTTP 413. */
    PAYLOAD_TOO_LARGE("payload_too_large", "The document is too large for Supertext."),

    /** HTTP 429 after the retries. */
    TOO_MANY_REQUESTS("too_many_requests", "Too many requests to Supertext. Please try again shortly."),

    /** HTTP 5xx. */
    SERVICE_UNAVAILABLE("service_unavailable", "The Supertext service is unavailable."),

    /** Any other HTTP status. */
    UNEXPECTED_STATUS("unexpected_status", "Supertext sent an unexpected HTTP status."),

    /** No HTTP answer. */
    TRANSPORT_ERROR("transport_error", "Could not reach Supertext."),

    /** The answer lacks what it should carry. */
    INCOMPLETE_RESPONSE("incomplete_response", "The Supertext answer is incomplete."),

    /** Status error (AI file) or failed (human review). */
    TRANSLATION_ERROR("translation_error", "Supertext failed to translate."),

    /** The file was deleted before it could be downloaded. */
    FILE_DELETED("file_deleted", "The Supertext file was deleted before it could be downloaded."),

    /** Waited longer than the timeout. */
    TIMEOUT("timeout", "Timed out waiting for the Supertext translation to finish."),

    /** A webhook request that isn't a valid, signed event. */
    INVALID_WEBHOOK("invalid_webhook", "The webhook request is not a valid, signed Supertext event."),
    ;

    override fun toString(): String = value
}

/**
 * Any failure of the v2 client (spec/v2/errors.json). [detail] is the API's explanation (safe to show),
 * [apiErrorCode] the problem's `code`, [errorId] its `error_id` (quote it to support), [reason] its `reason`.
 * Never contains the API key.
 */
public class SupertextException(
    public val code: ErrorCode,
    public val status: Int? = null,
    detail: String? = null,
    apiErrorCode: String? = null,
    errorId: String? = null,
    reason: String? = null,
    cause: Throwable? = null,
) : RuntimeException(buildMessage(code, status, detail?.ifEmpty { null }, errorId?.ifEmpty { null }), cause) {
    /** The API's explanation, at most 200 characters. */
    public val detail: String? = detail?.ifEmpty { null }

    /** The problem's `code`, e.g. `validation_error`. */
    public val apiErrorCode: String? = apiErrorCode?.ifEmpty { null }

    /** The problem's `error_id`: quote it to Supertext support. */
    public val errorId: String? = errorId?.ifEmpty { null }

    /** The problem's `reason`, e.g. `insufficient_credit`. */
    public val reason: String? = reason?.ifEmpty { null }

    public companion object {
        private val TAGS = Regex("<[^>]*>")

        private fun buildMessage(code: ErrorCode, status: Int?, detail: String?, errorId: String?): String = buildString {
            append(code.message)
            if (status != null) append(" HTTP ").append(status).append('.')
            if (detail != null) append(" Details: ").append(detail)
            if (errorId != null) append(" (error id ").append(errorId).append(')')
        }

        /** Maps a non-2xx answer (problem+json) to an error. */
        @JvmStatic
        public fun forResponse(status: Int, body: String): SupertextException {
            val json = try {
                Json.parse(body) as? Map<*, *>
            } catch (e: IllegalArgumentException) {
                null
            }
            fun text(name: String): String? = (json?.get(name) as? String)?.ifEmpty { null }
            val detail = cut(text("detail") ?: TAGS.replace(body, ""))
            val code = when {
                status == 401 || status == 403 -> ErrorCode.AUTHENTICATION_FAILURE
                status == 402 -> ErrorCode.INSUFFICIENT_CREDIT
                status == 404 -> ErrorCode.NOT_FOUND
                status == 409 -> ErrorCode.CONFLICT
                status == 413 -> ErrorCode.PAYLOAD_TOO_LARGE
                status == 422 -> ErrorCode.INVALID_REQUEST
                status == 429 -> ErrorCode.TOO_MANY_REQUESTS
                status in 500..599 -> ErrorCode.SERVICE_UNAVAILABLE
                else -> ErrorCode.UNEXPECTED_STATUS
            }
            return SupertextException(code, status, detail, text("code"), text("error_id"), text("reason"))
        }

        /** The error for a polled status, or `null`: AI file (`file`) error/deleted, human review (`fused`) failed. */
        @JvmStatic
        public fun forStatusValue(kind: String, status: String, error: String?): SupertextException? {
            val detail = cut(error ?: "")
            return when {
                (kind == "file" && status == "error") || (kind == "fused" && status == "failed") ->
                    SupertextException(ErrorCode.TRANSLATION_ERROR, detail = detail)
                kind == "file" && status == "deleted" -> SupertextException(ErrorCode.FILE_DELETED)
                else -> null
            }
        }

        internal fun isAsciiSpace(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000c'

        private fun cut(text: String): String? {
            val trimmed = text.trim(::isAsciiSpace)
            if (trimmed.isEmpty()) return null
            return if (trimmed.codePointCount(0, trimmed.length) <= 200) trimmed else trimmed.substring(0, trimmed.offsetByCodePoints(0, 200))
        }
    }
}
