package com.supertext.sdk.v2;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Any failure of the v2 client (spec/v2/errors.json). {@link #getDetail()} is the API's explanation (safe to
 * show), {@link #getApiErrorCode()} the problem's {@code code}, {@link #getErrorId()} its {@code error_id}
 * (quote it to support), {@link #getReason()} its {@code reason}. Never contains the API key.
 */
public class SupertextException extends RuntimeException {

    private static final long serialVersionUID = 1L;
    private static final Pattern TAGS = Pattern.compile("<[^>]*>");

    private final ErrorCode code;
    private final Integer status;
    private final String detail;
    private final String apiErrorCode;
    private final String errorId;
    private final String reason;

    /**
     * An error with only a code.
     *
     * @param code the code
     */
    public SupertextException(ErrorCode code) {
        this(code, null, null, null, null, null, null);
    }

    /**
     * An error with everything that is known; {@code null} for what isn't.
     *
     * @param code         the code
     * @param status       HTTP status
     * @param detail       the API's explanation
     * @param apiErrorCode the problem's {@code code}
     * @param errorId      the problem's {@code error_id}
     * @param reason       the problem's {@code reason}
     * @param cause        the cause
     */
    public SupertextException(ErrorCode code, Integer status, String detail, String apiErrorCode, String errorId, String reason, Throwable cause) {
        super(message(code, status, empty(detail), empty(errorId)), cause);
        this.code = code;
        this.status = status;
        this.detail = empty(detail);
        this.apiErrorCode = empty(apiErrorCode);
        this.errorId = empty(errorId);
        this.reason = empty(reason);
    }

    private static String message(ErrorCode code, Integer status, String detail, String errorId) {
        String message = code.message();
        if (status != null) {
            message += " HTTP " + status + ".";
        }
        if (detail != null) {
            message += " Details: " + detail;
        }
        if (errorId != null) {
            message += " (error id " + errorId + ")";
        }
        return message;
    }

    private static String empty(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    /** @return what went wrong */
    public ErrorCode getCode() {
        return code;
    }

    /** @return the HTTP status, or {@code null} */
    public Integer getStatus() {
        return status;
    }

    /** @return the API's explanation, at most 200 characters, or {@code null} */
    public String getDetail() {
        return detail;
    }

    /** @return the problem's {@code code}, or {@code null} */
    public String getApiErrorCode() {
        return apiErrorCode;
    }

    /** @return the problem's {@code error_id}, or {@code null} */
    public String getErrorId() {
        return errorId;
    }

    /** @return the problem's {@code reason}, e.g. {@code insufficient_credit}, or {@code null} */
    public String getReason() {
        return reason;
    }

    /**
     * Maps a non-2xx answer (problem+json) to an error.
     *
     * @param status HTTP status
     * @param body   the body
     * @return the error
     */
    public static SupertextException forResponse(int status, String body) {
        Map<?, ?> json = null;
        try {
            Object parsed = Json.parse(body);
            if (parsed instanceof Map) {
                json = (Map<?, ?>) parsed;
            }
        } catch (IllegalArgumentException e) {
            // Not JSON.
        }
        String apiDetail = text(json, "detail");
        String detail = cut(apiDetail != null ? apiDetail : TAGS.matcher(body).replaceAll(""));
        ErrorCode code;
        if (status == 401 || status == 403) {
            code = ErrorCode.AUTHENTICATION_FAILURE;
        } else if (status == 402) {
            code = ErrorCode.INSUFFICIENT_CREDIT;
        } else if (status == 404) {
            code = ErrorCode.NOT_FOUND;
        } else if (status == 409) {
            code = ErrorCode.CONFLICT;
        } else if (status == 413) {
            code = ErrorCode.PAYLOAD_TOO_LARGE;
        } else if (status == 422) {
            code = ErrorCode.INVALID_REQUEST;
        } else if (status == 429) {
            code = ErrorCode.TOO_MANY_REQUESTS;
        } else if (status >= 500 && status <= 599) {
            code = ErrorCode.SERVICE_UNAVAILABLE;
        } else {
            code = ErrorCode.UNEXPECTED_STATUS;
        }
        return new SupertextException(code, status, detail, text(json, "code"), text(json, "error_id"), text(json, "reason"), null);
    }

    /**
     * The error for a polled status, or {@code null}: AI file ({@code file}) error/deleted, human review ({@code fused}) failed.
     *
     * @param kind   {@code file} or {@code fused}
     * @param status the polled status
     * @param error  the status body's {@code error}
     * @return the error, or {@code null}
     */
    public static SupertextException forStatusValue(String kind, String status, String error) {
        String detail = cut(error == null ? "" : error);
        if (("file".equals(kind) && "error".equals(status)) || ("fused".equals(kind) && "failed".equals(status))) {
            return new SupertextException(ErrorCode.TRANSLATION_ERROR, null, detail, null, null, null, null);
        }
        if ("file".equals(kind) && "deleted".equals(status)) {
            return new SupertextException(ErrorCode.FILE_DELETED);
        }
        return null;
    }

    private static String text(Map<?, ?> json, String name) {
        Object value = json == null ? null : json.get(name);
        return value instanceof String && !((String) value).isEmpty() ? (String) value : null;
    }

    private static String cut(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isAsciiSpace(text.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiSpace(text.charAt(end - 1))) {
            end--;
        }
        String trimmed = text.substring(start, end);
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.codePointCount(0, trimmed.length()) <= 200 ? trimmed : trimmed.substring(0, trimmed.offsetByCodePoints(0, 200));
    }

    static boolean isAsciiSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f';
    }
}
