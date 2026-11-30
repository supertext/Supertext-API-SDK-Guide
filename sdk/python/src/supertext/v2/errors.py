"""The one exception the v2 client raises, and its error codes (spec/v2/errors.json)."""

from __future__ import annotations

import contextlib
import json
import re
from typing import Final, Literal

_ASCII_SPACE: Final = " \t\n\r\f"


class ErrorCode:
    """The values of :attr:`SupertextError.code`. The strings are fixed and shared by all Supertext SDKs."""

    MISSING_API_KEY: Final = "missing_api_key"
    AUTHENTICATION_FAILURE: Final = "authentication_failure"
    INSUFFICIENT_CREDIT: Final = "insufficient_credit"
    INVALID_REQUEST: Final = "invalid_request"
    UNSUPPORTED_LANGUAGE: Final = "unsupported_language"
    NOT_FOUND: Final = "not_found"
    CONFLICT: Final = "conflict"
    PAYLOAD_TOO_LARGE: Final = "payload_too_large"
    TOO_MANY_REQUESTS: Final = "too_many_requests"
    SERVICE_UNAVAILABLE: Final = "service_unavailable"
    UNEXPECTED_STATUS: Final = "unexpected_status"
    TRANSPORT_ERROR: Final = "transport_error"
    INCOMPLETE_RESPONSE: Final = "incomplete_response"
    TRANSLATION_ERROR: Final = "translation_error"
    FILE_DELETED: Final = "file_deleted"
    TIMEOUT: Final = "timeout"
    INVALID_WEBHOOK: Final = "invalid_webhook"


_MESSAGES: Final = {
    ErrorCode.MISSING_API_KEY: "No Supertext API key is configured.",
    ErrorCode.AUTHENTICATION_FAILURE: "Supertext rejected the API key. Please check it.",
    ErrorCode.INSUFFICIENT_CREDIT: "The Supertext credit balance does not cover this request. Please top up.",
    ErrorCode.INVALID_REQUEST: "Supertext rejected the request.",
    ErrorCode.UNSUPPORTED_LANGUAGE: "This language has no Supertext language code. Map it to a Supertext language.",
    ErrorCode.NOT_FOUND: "Not found at Supertext (expired or already deleted).",
    ErrorCode.CONFLICT: "Supertext refused the change.",
    ErrorCode.PAYLOAD_TOO_LARGE: "The document is too large for Supertext.",
    ErrorCode.TOO_MANY_REQUESTS: "Too many requests to Supertext. Please try again shortly.",
    ErrorCode.SERVICE_UNAVAILABLE: "The Supertext service is unavailable.",
    ErrorCode.UNEXPECTED_STATUS: "Supertext sent an unexpected HTTP status.",
    ErrorCode.TRANSPORT_ERROR: "Could not reach Supertext.",
    ErrorCode.INCOMPLETE_RESPONSE: "The Supertext answer is incomplete.",
    ErrorCode.TRANSLATION_ERROR: "Supertext failed to translate.",
    ErrorCode.FILE_DELETED: "The Supertext file was deleted before it could be downloaded.",
    ErrorCode.TIMEOUT: "Timed out waiting for the Supertext translation to finish.",
    ErrorCode.INVALID_WEBHOOK: "The webhook request is not a valid, signed Supertext event.",
}


class SupertextError(Exception):
    """Any failure of the v2 client.

    ``code`` is one of :class:`ErrorCode`. ``detail`` is the API's explanation (safe to show),
    ``api_error_code`` the problem's ``code``, ``error_id`` its ``error_id`` (quote it to support),
    ``reason`` its ``reason`` (e.g. ``insufficient_credit``). The API key never appears in any of these.
    """

    def __init__(
        self,
        code: str,
        *,
        status: int | None = None,
        detail: str | None = None,
        api_error_code: str | None = None,
        error_id: str | None = None,
        reason: str | None = None,
    ) -> None:
        self.code = code
        self.message = _MESSAGES.get(code, "Supertext request failed.")
        self.status = status
        self.detail = detail
        self.api_error_code = api_error_code
        self.error_id = error_id
        self.reason = reason
        super().__init__(self.message)

    def __str__(self) -> str:
        text = self.message
        if self.status is not None:
            text += f" (HTTP {self.status})"
        if self.detail:
            text += f" {self.detail}"
        if self.error_id:
            text += f" (error id {self.error_id})"
        return text

    def __repr__(self) -> str:
        return f"SupertextError(code={self.code!r}, status={self.status!r}, detail={self.detail!r})"


def _cut(text: str) -> str | None:
    return text.strip(_ASCII_SPACE)[:200] or None


def error_for_response(status: int, body: str) -> SupertextError:
    """Maps a non-2xx answer (problem+json) to a :class:`SupertextError`."""
    data: object = None
    with contextlib.suppress(ValueError):
        data = json.loads(body) if body.strip() else None
    fields = data if isinstance(data, dict) else {}

    def text(name: str) -> str | None:
        value = fields.get(name)
        return value if isinstance(value, str) and value else None

    detail = _cut(text("detail") or re.sub(r"<[^>]*>", "", body))
    if status in (401, 403):
        code = ErrorCode.AUTHENTICATION_FAILURE
    elif status == 402:
        code = ErrorCode.INSUFFICIENT_CREDIT
    elif status == 404:
        code = ErrorCode.NOT_FOUND
    elif status == 409:
        code = ErrorCode.CONFLICT
    elif status == 413:
        code = ErrorCode.PAYLOAD_TOO_LARGE
    elif status == 422:
        code = ErrorCode.INVALID_REQUEST
    elif status == 429:
        code = ErrorCode.TOO_MANY_REQUESTS
    elif 500 <= status <= 599:
        code = ErrorCode.SERVICE_UNAVAILABLE
    else:
        code = ErrorCode.UNEXPECTED_STATUS
    return SupertextError(
        code,
        status=status,
        detail=detail,
        api_error_code=text("code"),
        error_id=text("error_id"),
        reason=text("reason"),
    )


def error_for_status_value(
    kind: Literal["file", "fused"], status: str, error: str | None = None
) -> SupertextError | None:
    """The error for a polled status, or ``None``: AI file ``error``/``deleted``, human review ``failed``."""
    detail = _cut(error or "")
    if kind == "file" and status == "error":
        return SupertextError(ErrorCode.TRANSLATION_ERROR, detail=detail)
    if kind == "file" and status == "deleted":
        return SupertextError(ErrorCode.FILE_DELETED)
    if kind == "fused" and status == "failed":
        return SupertextError(ErrorCode.TRANSLATION_ERROR, detail=detail)
    return None
