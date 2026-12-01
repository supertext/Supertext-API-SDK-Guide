"""Client for the Supertext API v2 (api-platform.supertext.com/v1, Bearer keys)."""

from __future__ import annotations

import contextlib
import json
import re
import time
import uuid
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass, field
from typing import Any, Final, Literal
from urllib.parse import quote, unquote, urlencode

from ..transport import HttpRequest, HttpResponse, Transport, UrllibTransport
from ..v1 import html_document
from ..v1.api_key_check import KEY_CHECK_TIMEOUT, ApiKeyCheck, ApiKeyCheckStatus, iso_seconds
from ..v1.api_key_check import api_key_fingerprint as v1_api_key_fingerprint
from ..v1.client import plan_batches, retry_delay_ms
from ..v1.html_document import Segment
from .errors import ErrorCode, SupertextError, error_for_response, error_for_status_value

LIVE_BASE_URL: Final = "https://api-platform.supertext.com/v1/"

DEFAULT_MAX_TEXT_CHARACTERS: Final = 10_000
"""Characters per ``POST translate/ai/text``: the API's limit."""

Politeness = Literal["default", "more", "less"]
TagHandling = Literal["none", "xml", "html"]
FileContent = bytes | str

_USER_AGENT: Final = "supertext-sdk-python"
_ASCII_SPACE: Final = " \t\n\r\f"
_BEARER = re.compile(r"^bearer(?:[ \t\n\r\f]+|$)", re.IGNORECASE)


def auth_header(api_key: str | None) -> str:
    """The ``Authorization`` value for a pasted key (spec/v2/auth-header.json): ``Bearer <key>``."""
    key = _BEARER.sub("", (api_key or "").strip(_ASCII_SPACE)).strip(_ASCII_SPACE)
    if not key:
        raise SupertextError(ErrorCode.MISSING_API_KEY)
    return f"Bearer {key}"


def api_key_fingerprint(api_key: str | None) -> str:
    """SHA-256 (lower-case hex) of the key as :func:`auth_header` sends it; '' for a blank key."""
    try:
        key = auth_header(api_key)[len("Bearer ") :]
    except SupertextError:
        return ""
    # The same SHA-256 as v1's fingerprint: v1 strips exactly the prefix added here and hashes the key.
    return v1_api_key_fingerprint("Supertext-Auth-Key " + key)


def key_check_from_error(error: BaseException, checked_at: str, fingerprint: str) -> ApiKeyCheck:
    """The check for a failed ``GET account``."""
    if not isinstance(error, SupertextError):
        return ApiKeyCheck("error", checked_at, None, None, fingerprint)
    http_status = error.status
    status: ApiKeyCheckStatus
    if error.code == ErrorCode.MISSING_API_KEY:
        status = "missing"
    elif http_status in (401, 403):
        status = "invalid"
    elif http_status is None or http_status >= 500:
        status = "unreachable"
    else:
        status = "error"
    return ApiKeyCheck(
        status, checked_at, http_status, error.api_error_code[:100] if error.api_error_code else None, fingerprint
    )


def _blank(text: str) -> bool:
    return not text.strip(_ASCII_SPACE)


@dataclass(frozen=True)
class PlannedRequest:
    """``text``: plain texts; ``html``: HTML (tag_handling html); ``file``: an HTML document for translate/ai/file."""

    kind: Literal["text", "html", "file"]
    keys: list[str]


def plan_requests(
    segments: Mapping[str, Segment], max_characters: int = DEFAULT_MAX_TEXT_CHARACTERS
) -> list[PlannedRequest]:
    """Splits segments into requests (spec/v2/batching.json)."""
    plain: list[str] = []
    html: list[str] = []
    oversized: dict[str, Segment] = {}
    for key, segment in segments.items():
        if _blank(segment.text):
            continue
        if len(segment.text) > max_characters:
            oversized[key] = segment
        else:
            (html if segment.html else plain).append(key)
    out: list[PlannedRequest] = []
    for kind, keys in (("text", plain), ("html", html)):
        current: list[str] = []
        size = 0
        for key in keys:
            length = len(segments[key].text)
            if current and size + length > max_characters:
                out.append(PlannedRequest(kind, current))  # type: ignore[arg-type]
                current, size = [], 0
            current.append(key)
            size += length
        if current:
            out.append(PlannedRequest(kind, current))  # type: ignore[arg-type]
    out.extend(PlannedRequest("file", batch) for batch in plan_batches(oversized))
    return out


@dataclass(frozen=True)
class TextTranslation:
    translations: list[str]
    """One translation per input text, same order."""
    detected_source_lang: str | None = None
    enforced_terms: dict[str, str] | None = None
    """Glossary terms applied; ``None`` when no glossary was sent."""
    request_id: str | None = None


@dataclass(frozen=True)
class Quote:
    character_count: int
    prices: dict[str, float]
    """Keyed by lower-case currency code; not rounded to the cent."""


@dataclass(frozen=True)
class FileStatus:
    status: str
    """``translating``, ``done``, ``error``, ``deleted``."""
    error: str | None = None
    estimated_seconds_left: int | None = None
    detected_source_lang: str | None = None


@dataclass(frozen=True)
class DownloadedFile:
    content: bytes
    filename: str | None = None
    """From ``Content-Disposition``, when present."""


@dataclass(frozen=True)
class DetectedLanguage:
    lang_code: str
    confidence: float | None
    supports_translation: bool


@dataclass(frozen=True)
class Account:
    workspace_id: str
    workspace_name: str
    api_key_name: str
    api_key_prefix: str
    api_key_expires_at: str


@dataclass(frozen=True)
class FeatureSupport:
    source_lang: str
    target_lang: str
    features: tuple[str, ...]
    """``supports_politeness``, ``supports_glossary``, ``supports_fused_translation``."""


@dataclass(frozen=True)
class FusedOrder:
    translation_id: str
    briefing_applied: bool
    """True: Optimisation (with briefing); False: Verification."""
    service_label: str
    request_id: str | None = None


@dataclass(frozen=True)
class FusedStatus:
    status: str
    """``in_progress``, ``completed``, ``failed``."""
    detected_source_lang: str | None
    estimated_seconds_left: int
    """Negative: the promised delivery time has passed."""
    error: str | None


@dataclass(frozen=True)
class FusedQuote:
    prices: dict[str, float]
    estimated_duration_seconds: int
    word_count: int
    character_count: int | None
    """Files only."""
    briefing_applied: bool
    service_label: str


@dataclass(frozen=True)
class Webhook:
    id: str
    url: str
    event_types: tuple[str, ...]
    description: str | None
    status: str
    disabled_reason: str | None
    created_at: str
    last_delivery_at: str | None
    last_failure_at: str | None
    last_failure_reason: str | None
    consecutive_failures: int
    secret: str | None = field(default=None, repr=False)
    """Only on :meth:`SupertextClient.create_webhook`: the signing secret (``whsec_…``), shown once."""


@dataclass(frozen=True)
class WebhookTestResult:
    delivered: bool
    status_code: int | None
    error: str | None
    duration_ms: int


_UNSET: Any = object()

_TYPES: Final = {
    "html": "text/html",
    "htm": "text/html",
    "txt": "text/plain",
    "srt": "application/x-subrip",
    "pdf": "application/pdf",
    "docx": "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "pptx": "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "xlsx": "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
}


def content_type_for(filename: str) -> str:
    """The Content-Type for a file name's extension; else ``application/octet-stream``."""
    _, dot, ext = filename.rpartition(".")
    return _TYPES.get(ext.lower(), "application/octet-stream") if dot else "application/octet-stream"


def filename_from(disposition: str | None) -> str | None:
    """The file name of a ``Content-Disposition`` header (``filename*=UTF-8''…`` preferred)."""
    if not disposition:
        return None
    star = re.search(r"filename\*\s*=\s*UTF-8''([^;]+)", disposition, re.IGNORECASE)
    if star:
        with contextlib.suppress(UnicodeDecodeError):
            return unquote(star.group(1).strip(), errors="strict")
    plain = re.search(r'filename\s*=\s*(?:"([^"]*)"|([^;\s]+))', disposition, re.IGNORECASE)
    return (plain.group(1) if plain.group(1) is not None else plain.group(2)) if plain else None


class SupertextClient:
    """Client for the Supertext API v2.

    A blank API key doesn't fail here: the first request raises ``SupertextError(missing_api_key)``
    without sending anything. Times are in seconds.
    """

    def __init__(
        self,
        api_key: str | None,
        *,
        base_url: str = LIVE_BASE_URL,
        poll_interval: float = 2.0,
        timeout: float = 180.0,
        request_timeout: float = 30.0,
        max_retries: int = 4,
        user_agent: str | None = None,
        transport: Transport | None = None,
        sleep: Callable[[float], None] = time.sleep,
        clock: Callable[[], float] = time.monotonic,
        now: Callable[[], float] = time.time,
    ) -> None:
        self._api_key = api_key or ""
        self.base_url = (base_url or LIVE_BASE_URL).rstrip("/") + "/"
        self.poll_interval = poll_interval
        self.timeout = timeout
        self.request_timeout = request_timeout
        self.max_retries = max_retries
        self.user_agent = f"{_USER_AGENT} {user_agent}" if user_agent else _USER_AGENT
        self._transport: Transport = transport or UrllibTransport()
        self._sleep = sleep
        self._clock = clock
        self._now = now

    def __repr__(self) -> str:
        return f"SupertextClient(base_url={self.base_url!r})"

    # -- Account and features ----------------------------------------------------------------

    def get_account(self) -> Account:
        """The workspace and key behind the API key. Cost-free."""
        o = self._json("GET", "account")
        return Account(
            *(
                _text(o.get(k))
                for k in ("workspace_id", "workspace_name", "api_key_name", "api_key_prefix", "api_key_expires_at")
            )
        )

    def get_features(self, source_lang: str | None = None, target_lang: str | None = None) -> list[FeatureSupport]:
        """The language pairs and their features, optionally filtered. Cost-free."""
        query = {k: v for k, v in (("source_lang", source_lang), ("target_lang", target_lang)) if v}
        items = self._json("GET", "features?" + urlencode(query) if query else "features").get("supported_features")
        result = []
        for item in items if isinstance(items, list) else []:
            entry = item if isinstance(item, dict) else {}
            source, target = entry.get("source_lang"), entry.get("target_lang")
            if isinstance(source, str) and isinstance(target, str):
                result.append(FeatureSupport(source, target, tuple(_strings(entry.get("features")))))
        return result

    def validate_api_key(self) -> None:
        """Raises :class:`SupertextError` unless the key is accepted (``GET account``)."""
        self._request("GET", "account")

    def check_api_key(self) -> ApiKeyCheck:
        """The automatic key check (spec/v2/api-key-check.json). Never raises."""
        checked_at = iso_seconds(self._now())
        fingerprint = api_key_fingerprint(self._api_key)
        if not fingerprint:
            return ApiKeyCheck("missing", checked_at, None, None, fingerprint)
        try:
            response = self._request("GET", "account", timeout=min(KEY_CHECK_TIMEOUT, self.request_timeout))
        except Exception as error:
            return key_check_from_error(error, checked_at, fingerprint)
        return ApiKeyCheck("ok", checked_at, response.status, None, fingerprint)

    # -- Text --------------------------------------------------------------------------------

    def translate_text(
        self,
        texts: Sequence[str],
        target_lang: str,
        source_lang: str | None = None,
        politeness: Politeness = "default",
        glossary: Mapping[str, str] | None = None,
        tag_handling: TagHandling = "none",
    ) -> TextTranslation:
        """One ``POST translate/ai/text``: the translations in input order. Codes are sent as given."""
        o = self._json(
            "POST",
            "translate/ai/text",
            _json_body(_text_payload(texts, target_lang, source_lang, politeness, glossary, tag_handling)),
        )
        raw = o.get("translated_text")
        translations = _strings(raw)
        if not isinstance(raw, list) or len(translations) != len(texts):
            raise SupertextError(ErrorCode.INCOMPLETE_RESPONSE, detail=f"expected {len(texts)} translations")
        return TextTranslation(
            translations,
            _text_or_none(o.get("detected_source_lang")),
            _string_map(o.get("enforced_terms")),
            _text_or_none(o.get("request_id")),
        )

    def quote_text(
        self,
        texts: Sequence[str],
        target_lang: str,
        source_lang: str | None = None,
        politeness: Politeness = "default",
        glossary: Mapping[str, str] | None = None,
        tag_handling: TagHandling = "none",
    ) -> Quote:
        """What :meth:`translate_text` would cost (a free dry run)."""
        return _quote(
            self._json(
                "POST",
                "translate/ai/text/quote",
                _json_body(_text_payload(texts, target_lang, source_lang, politeness, glossary, tag_handling)),
            )
        )

    def translate_texts(
        self,
        segments: Mapping[str, Segment | str],
        target_lang: str,
        source_lang: str | None = None,
        politeness: Politeness = "default",
        glossary: Mapping[str, str] | None = None,
        max_characters: int = DEFAULT_MAX_TEXT_CHARACTERS,
    ) -> dict[str, str]:
        """Translates texts by key (spec/v2/batching.json); ``{key: translation}`` in input order, blanks unchanged."""
        if not (target_lang or "").strip(_ASCII_SPACE):
            raise SupertextError(ErrorCode.UNSUPPORTED_LANGUAGE)
        items = {key: value if isinstance(value, Segment) else Segment(value) for key, value in segments.items()}
        result = {key: segment.text for key, segment in items.items()}
        for planned in plan_requests(items, max_characters):
            batch = [items[key] for key in planned.keys]
            if planned.kind == "file":
                translated = self.translate_html(
                    html_document.build(batch), target_lang, source_lang, politeness, glossary
                )
                texts = html_document.parse(translated, batch)
                missing = [key for key, text in zip(planned.keys, texts, strict=True) if text is None]
                if missing:
                    raise SupertextError(ErrorCode.INCOMPLETE_RESPONSE, detail="missing: " + ", ".join(missing))
                result.update({key: text or "" for key, text in zip(planned.keys, texts, strict=True)})
            else:
                out = self.translate_text(
                    [s.text for s in batch],
                    target_lang,
                    source_lang,
                    politeness,
                    glossary,
                    "html" if planned.kind == "html" else "none",
                )
                result.update(zip(planned.keys, out.translations, strict=True))
        return result

    # -- AI file translation -------------------------------------------------------------------

    def submit_file(
        self,
        content: FileContent,
        filename: str,
        target_lang: str,
        source_lang: str | None = None,
        politeness: Politeness = "default",
        glossary: Mapping[str, str] | None = None,
        use_ocr: bool | None = None,
    ) -> str:
        """Uploads a document for AI translation and returns its file id."""
        body = _file_form(content, filename, target_lang, source_lang, politeness, glossary, use_ocr)
        file_id = _text_or_none(self._json("POST", "translate/ai/file", body).get("file_id"))
        if file_id is None:
            raise SupertextError(ErrorCode.INCOMPLETE_RESPONSE, detail="no file_id")
        return file_id

    def get_file_status(self, file_id: str) -> FileStatus:
        o = self._json("GET", f"translate/ai/file/{quote(file_id, safe='')}/status")
        return FileStatus(
            _text(o.get("status")),
            _text_or_none(o.get("error")),
            _int_or_none(o.get("estimated_duration_left_in_seconds")),
            _text_or_none(o.get("detected_source_lang")),
        )

    def wait_for_file(self, file_id: str) -> FileStatus:
        """Polls until ``done``; raises ``translation_error``, ``file_deleted`` or ``timeout``."""
        started = self._clock()
        while True:
            status = self.get_file_status(file_id)
            if status.status == "done":
                return status
            failure = error_for_status_value("file", status.status, status.error)
            if failure:
                raise failure
            if self._clock() + self.poll_interval - started > self.timeout:
                raise SupertextError(ErrorCode.TIMEOUT)
            self._sleep(self.poll_interval)

    def download_file(self, file_id: str) -> DownloadedFile | None:
        """The translated document, or ``None`` while it isn't ready (HTTP 202)."""
        return _download(self._request("GET", f"translate/ai/file/{quote(file_id, safe='')}/translation"))

    def delete_file(self, file_id: str) -> None:
        """Deletes the document and its translation. Never raises."""
        with contextlib.suppress(Exception):
            self._request("DELETE", f"translate/ai/file/{quote(file_id, safe='')}")

    def translate_file(
        self,
        content: FileContent,
        filename: str,
        target_lang: str,
        source_lang: str | None = None,
        politeness: Politeness = "default",
        glossary: Mapping[str, str] | None = None,
        use_ocr: bool | None = None,
    ) -> DownloadedFile:
        """Upload, wait, download, and always delete."""
        file_id = self.submit_file(content, filename, target_lang, source_lang, politeness, glossary, use_ocr)
        try:
            self.wait_for_file(file_id)
            downloaded = self.download_file(file_id)
            if downloaded is None or not downloaded.content:
                raise SupertextError(ErrorCode.INCOMPLETE_RESPONSE, detail="empty document")
            return downloaded
        finally:
            self.delete_file(file_id)

    def translate_html(
        self,
        html: str,
        target_lang: str,
        source_lang: str | None = None,
        politeness: Politeness = "default",
        glossary: Mapping[str, str] | None = None,
    ) -> str:
        """One HTML document through the file endpoint (as ``content.html``)."""
        return self.translate_file(html, "content.html", target_lang, source_lang, politeness, glossary).content.decode(
            "utf-8", errors="replace"
        )

    def quote_file(
        self,
        content: FileContent,
        filename: str,
        target_lang: str,
        source_lang: str | None = None,
        politeness: Politeness = "default",
        glossary: Mapping[str, str] | None = None,
        use_ocr: bool | None = None,
    ) -> Quote:
        return _quote(
            self._json(
                "POST",
                "translate/ai/file/quote",
                _file_form(content, filename, target_lang, source_lang, politeness, glossary, use_ocr),
            )
        )

    # -- Language detection --------------------------------------------------------------------

    def detect_language(self, text: str) -> list[DetectedLanguage]:
        """The language of a text (the first 500 characters are read). Empty when none was found."""
        return _detected(self._json("POST", "detect-languages/text", _json_body({"text": text})))

    def quote_detection(self, text: str) -> Quote:
        return _quote(self._json("POST", "detect-languages/text/quote", _json_body({"text": text})))

    def detect_file_language(self, content: FileContent, filename: str) -> list[DetectedLanguage]:
        return _detected(self._json("POST", "detect-languages/file", _multipart([], content, filename)))

    def quote_file_detection(self, content: FileContent, filename: str) -> Quote:
        return _quote(self._json("POST", "detect-languages/file/quote", _multipart([], content, filename)))

    # -- Human review ("fused") ------------------------------------------------------------------

    def order_fused_text(
        self,
        text: str,
        source_lang: str,
        target_lang: str,
        politeness: Politeness = "default",
        briefing: str | None = None,
        idempotency_key: str | None = None,
    ) -> FusedOrder:
        """Orders a reviewed translation; the source language is required. Charged when accepted."""
        extra = {"Idempotency-Key": idempotency_key} if idempotency_key else {}
        return _fused_order(
            self._json(
                "POST",
                "translate/fused/text",
                _json_body(_fused_payload(text, source_lang, target_lang, politeness, briefing)),
                extra,
            )
        )

    def get_fused_text_status(self, translation_id: str) -> FusedStatus:
        return _fused_status(self._json("GET", f"translate/fused/text/{quote(translation_id, safe='')}/status"))

    def get_fused_text(self, translation_id: str) -> str | None:
        """The reviewed text, or ``None`` while it isn't delivered yet (HTTP 202)."""
        response = self._request("GET", f"translate/fused/text/{quote(translation_id, safe='')}/translation")
        if response.status == 202:
            return None
        value = _parse_object(response.text).get("translated_text")
        if not isinstance(value, str):
            raise SupertextError(ErrorCode.INCOMPLETE_RESPONSE, detail="no translated_text")
        return value

    def quote_fused_text(
        self,
        text: str,
        source_lang: str,
        target_lang: str,
        politeness: Politeness = "default",
        briefing: str | None = None,
    ) -> FusedQuote:
        return _fused_quote(
            self._json(
                "POST",
                "translate/fused/text/quote",
                _json_body(_fused_payload(text, source_lang, target_lang, politeness, briefing)),
            )
        )

    def order_fused_file(
        self,
        content: FileContent,
        filename: str,
        source_lang: str,
        target_lang: str,
        politeness: Politeness = "default",
        briefing: str | None = None,
        use_ocr: bool | None = None,
    ) -> FusedOrder:
        """Orders a reviewed translation of a document; it comes back in its own format (HTML as HTML), a PDF as DOCX."""
        return _fused_order(
            self._json(
                "POST",
                "translate/fused/file",
                _fused_form(content, filename, source_lang, target_lang, politeness, briefing, use_ocr),
            )
        )

    def get_fused_file_status(self, translation_id: str) -> FusedStatus:
        return _fused_status(self._json("GET", f"translate/fused/file/{quote(translation_id, safe='')}/status"))

    def download_fused_file(self, translation_id: str) -> DownloadedFile | None:
        """The reviewed document, or ``None`` until a reviewer delivers (HTTP 202)."""
        return _download(self._request("GET", f"translate/fused/file/{quote(translation_id, safe='')}/translation"))

    def quote_fused_file(
        self,
        content: FileContent,
        filename: str,
        source_lang: str,
        target_lang: str,
        politeness: Politeness = "default",
        briefing: str | None = None,
        use_ocr: bool | None = None,
    ) -> FusedQuote:
        return _fused_quote(
            self._json(
                "POST",
                "translate/fused/file/quote",
                _fused_form(content, filename, source_lang, target_lang, politeness, briefing, use_ocr),
            )
        )

    # -- Webhooks ------------------------------------------------------------------------------

    def list_webhooks(self) -> list[Webhook]:
        items = self._json("GET", "webhooks").get("items")
        return [_webhook(_object(i)) for i in items] if isinstance(items, list) else []

    def create_webhook(self, url: str, event_types: Sequence[str], description: str | None = _UNSET) -> Webhook:
        """Registers a webhook; the result's ``secret`` is shown only once: store it."""
        body: dict[str, Any] = {"url": url, "event_types": list(event_types)}
        if description is not _UNSET:
            body["description"] = description
        return _webhook(self._json("POST", "webhooks", _json_body(body)), with_secret=True)

    def get_webhook(self, webhook_id: str) -> Webhook:
        return _webhook(self._json("GET", f"webhooks/{quote(webhook_id, safe='')}"))

    def update_webhook(
        self,
        webhook_id: str,
        *,
        url: str | None = None,
        event_types: Sequence[str] | None = None,
        description: str | None = _UNSET,
        enabled: bool | None = None,
    ) -> Webhook:
        """Changes only the fields given; ``description=None`` clears it, ``enabled=True`` switches it back on."""
        body: dict[str, Any] = {}
        if url is not None:
            body["url"] = url
        if event_types is not None:
            body["event_types"] = list(event_types)
        if description is not _UNSET:
            body["description"] = description
        if enabled is not None:
            body["enabled"] = enabled
        return _webhook(self._json("PATCH", f"webhooks/{quote(webhook_id, safe='')}", _json_body(body)))

    def delete_webhook(self, webhook_id: str) -> None:
        self._request("DELETE", f"webhooks/{quote(webhook_id, safe='')}")

    def test_webhook(self, webhook_id: str) -> WebhookTestResult:
        """Sends a test event (at most one per 5 seconds)."""
        o = self._json("POST", f"webhooks/{quote(webhook_id, safe='')}/test")
        return WebhookTestResult(
            o.get("delivered") is True,
            _int_or_none(o.get("status_code")),
            _text_or_none(o.get("error")),
            _int_or_none(o.get("duration_ms")) or 0,
        )

    # -- HTTP ----------------------------------------------------------------------------------

    def _json(
        self, method: str, path: str, body: tuple[bytes, str] | None = None, extra: Mapping[str, str] | None = None
    ) -> dict[str, Any]:
        return _parse_object(self._request(method, path, body=body, extra=extra).text)

    def _request(
        self,
        method: str,
        path: str,
        *,
        body: tuple[bytes, str] | None = None,
        timeout: float | None = None,
        extra: Mapping[str, str] | None = None,
    ) -> HttpResponse:
        authorization = auth_header(self._api_key)
        key = authorization[len("Bearer ") :]
        headers = {
            **(extra or {}),
            "Authorization": authorization,
            "Accept": "application/json, application/problem+json",
            "User-Agent": self.user_agent,
        }
        if body is not None:
            headers["Content-Type"] = body[1]
        request = HttpRequest(
            method,
            self.base_url + path,
            headers,
            body[0] if body else None,
            self.request_timeout if timeout is None else timeout,
        )
        attempt = 0
        while True:
            try:
                response = self._transport(request)
            except OSError as error:
                raise SupertextError(
                    ErrorCode.TRANSPORT_ERROR, detail=(str(error) or type(error).__name__).replace(key, "***")
                ) from None
            if response.status != 429 or attempt >= self.max_retries:
                break
            self._sleep(retry_delay_ms(attempt, response.header("Retry-After")) / 1000)
            attempt += 1
        if 200 <= response.status < 300:
            return response
        raise error_for_response(response.status, response.text.replace(key, "***"))


# -- Payloads --------------------------------------------------------------------------------------


def _required(code: str | None) -> str:
    value = (code or "").strip(_ASCII_SPACE)
    if not value:
        raise SupertextError(ErrorCode.UNSUPPORTED_LANGUAGE)
    return value


def _text_payload(
    texts: Sequence[str],
    target_lang: str,
    source_lang: str | None,
    politeness: str,
    glossary: Mapping[str, str] | None,
    tag_handling: str,
) -> dict[str, Any]:
    body: dict[str, Any] = {"text": list(texts), "target_lang": _required(target_lang)}
    source = (source_lang or "").strip(_ASCII_SPACE)
    if source:
        body["source_lang"] = source
    if politeness in ("more", "less"):
        body["politeness"] = politeness
    if glossary:
        body["glossary"] = dict(glossary)
    if tag_handling and tag_handling != "none":
        body["tag_handling"] = tag_handling
    return body


def _file_form(
    content: FileContent,
    filename: str,
    target_lang: str,
    source_lang: str | None,
    politeness: str,
    glossary: Mapping[str, str] | None,
    use_ocr: bool | None,
) -> tuple[bytes, str]:
    fields = [("target_lang", _required(target_lang))]
    source = (source_lang or "").strip(_ASCII_SPACE)
    if source:
        fields.append(("source_lang", source))
    if politeness in ("more", "less"):
        fields.append(("politeness", politeness))
    if glossary:
        fields.append(("glossary", json.dumps(dict(glossary), ensure_ascii=False, separators=(",", ":"))))
    if use_ocr is not None:
        fields.append(("use_ocr", "true" if use_ocr else "false"))
    return _multipart(fields, content, filename)


def _fused_payload(
    text: str, source_lang: str, target_lang: str, politeness: str, briefing: str | None
) -> dict[str, Any]:
    body: dict[str, Any] = {"text": text, "source_lang": _required(source_lang), "target_lang": _required(target_lang)}
    if politeness in ("more", "less"):
        body["politeness"] = politeness
    if briefing:
        body["briefing"] = briefing
    return body


def _fused_form(
    content: FileContent,
    filename: str,
    source_lang: str,
    target_lang: str,
    politeness: str,
    briefing: str | None,
    use_ocr: bool | None,
) -> tuple[bytes, str]:
    fields = [("target_lang", _required(target_lang)), ("source_lang", _required(source_lang))]
    if politeness in ("more", "less"):
        fields.append(("politeness", politeness))
    if briefing:
        fields.append(("briefing", briefing))
    if use_ocr is not None:
        fields.append(("use_ocr", "true" if use_ocr else "false"))
    return _multipart(fields, content, filename)


def _json_body(value: object) -> tuple[bytes, str]:
    return json.dumps(value, ensure_ascii=False).encode("utf-8"), "application/json"


def _multipart(fields: list[tuple[str, str]], content: FileContent, filename: str) -> tuple[bytes, str]:
    boundary = "supertext-" + uuid.uuid4().hex
    safe_name = re.sub(r'["\r\n\\]', "_", filename)
    data = content.encode("utf-8") if isinstance(content, str) else bytes(content)
    parts = [
        f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode()
        for name, value in fields
    ]
    parts.append(
        f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{safe_name}"\r\n'
        f"Content-Type: {content_type_for(filename)}\r\n\r\n".encode()
        + data
        + f"\r\n--{boundary}--\r\n".encode()
    )
    return b"".join(parts), f"multipart/form-data; boundary={boundary}"


# -- Answers (fields only count with the documented types) ----------------------------------------


def _parse_object(text: str) -> dict[str, Any]:
    try:
        data = json.loads(text)
    except ValueError:
        return {}
    return data if isinstance(data, dict) else {}


def _object(value: object) -> dict[str, Any]:
    return value if isinstance(value, dict) else {}


def _text(value: object) -> str:
    return value if isinstance(value, str) else ""


def _text_or_none(value: object) -> str | None:
    return value if isinstance(value, str) and value else None


def _int_or_none(value: object) -> int | None:
    return value if isinstance(value, int) and not isinstance(value, bool) else None


def _number(value: object) -> float | None:
    return float(value) if isinstance(value, int | float) and not isinstance(value, bool) else None


def _strings(value: object) -> list[str]:
    return [v for v in value if isinstance(v, str)] if isinstance(value, list) else []


def _string_map(value: object) -> dict[str, str] | None:
    return {k: v for k, v in value.items() if isinstance(v, str)} if isinstance(value, dict) else None


def _prices(value: object) -> dict[str, float]:
    return {k: float(v) for k, v in _object(value).items() if _number(v) is not None}


def _quote(o: dict[str, Any]) -> Quote:
    return Quote(_int_or_none(o.get("character_count")) or 0, _prices(o.get("prices")))


def _detected(o: dict[str, Any]) -> list[DetectedLanguage]:
    items = o.get("detected_languages")
    out = []
    for item in items if isinstance(items, list) else []:
        d = _object(item)
        if isinstance(d.get("lang_code"), str):
            out.append(
                DetectedLanguage(d["lang_code"], _number(d.get("confidence")), d.get("supports_translation") is True)
            )
    return out


def _fused_order(o: dict[str, Any]) -> FusedOrder:
    translation_id = _text_or_none(o.get("translation_id"))
    if translation_id is None:
        raise SupertextError(ErrorCode.INCOMPLETE_RESPONSE, detail="no translation_id")
    return FusedOrder(
        translation_id,
        o.get("briefing_applied") is True,
        _text(o.get("service_label")),
        _text_or_none(o.get("request_id")),
    )


def _fused_status(o: dict[str, Any]) -> FusedStatus:
    return FusedStatus(
        _text(o.get("status")),
        _text_or_none(o.get("detected_source_lang")),
        _int_or_none(o.get("estimated_duration_left_in_seconds")) or 0,
        _text_or_none(o.get("error")),
    )


def _fused_quote(o: dict[str, Any]) -> FusedQuote:
    return FusedQuote(
        _prices(o.get("prices")),
        _int_or_none(o.get("estimated_duration_in_seconds")) or 0,
        _int_or_none(o.get("word_count")) or 0,
        _int_or_none(o.get("character_count")),
        o.get("briefing_applied") is True,
        _text(o.get("service_label")),
    )


def _webhook(o: dict[str, Any], with_secret: bool = False) -> Webhook:
    return Webhook(
        id=_text(o.get("id")),
        url=_text(o.get("url")),
        event_types=tuple(_strings(o.get("event_types"))),
        description=_text_or_none(o.get("description")),
        status=_text(o.get("status")),
        disabled_reason=_text_or_none(o.get("disabled_reason")),
        created_at=_text(o.get("created_at")),
        last_delivery_at=_text_or_none(o.get("last_delivery_at")),
        last_failure_at=_text_or_none(o.get("last_failure_at")),
        last_failure_reason=_text_or_none(o.get("last_failure_reason")),
        consecutive_failures=_int_or_none(o.get("consecutive_failures")) or 0,
        secret=_text(o.get("secret")) if with_secret else None,
    )


def _download(response: HttpResponse) -> DownloadedFile | None:
    if response.status == 202:
        return None
    return DownloadedFile(response.body, filename_from(response.header("Content-Disposition")))
