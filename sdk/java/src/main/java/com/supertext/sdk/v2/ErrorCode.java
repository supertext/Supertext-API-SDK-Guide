package com.supertext.sdk.v2;

/** The error codes of the v2 client: fixed strings shared by all Supertext SDKs (spec/v2/errors.json). */
public enum ErrorCode {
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
    INVALID_WEBHOOK("invalid_webhook", "The webhook request is not a valid, signed Supertext event.");

    private final String value;
    private final String message;

    ErrorCode(String value, String message) {
        this.value = value;
        this.message = message;
    }

    /** @return the shared string, e.g. {@code insufficient_credit} */
    public String value() {
        return value;
    }

    /** @return an English message */
    public String message() {
        return message;
    }

    /**
     * The code for a shared string.
     *
     * @param value e.g. {@code not_found}
     * @return the code
     */
    public static ErrorCode fromValue(String value) {
        for (ErrorCode code : values()) {
            if (code.value.equals(value)) {
                return code;
            }
        }
        throw new IllegalArgumentException("Unknown Supertext error code: " + value);
    }

    @Override
    public String toString() {
        return value;
    }
}
