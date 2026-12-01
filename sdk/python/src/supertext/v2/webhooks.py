"""Verifying webhook requests (Standard Webhooks; spec/v2/webhooks.json)."""

from __future__ import annotations

import base64
import binascii
import hashlib
import hmac
import json
import re
import time
from collections.abc import Mapping
from dataclasses import dataclass, field
from typing import Any, Final

from .errors import ErrorCode, SupertextError

WEBHOOK_TOLERANCE_SECONDS: Final = 300
"""How far a webhook's timestamp may be from now, either way."""


class WebhookEventTypes:
    """The event types a webhook can subscribe to (``event_types`` of ``create_webhook`` /
    ``update_webhook``), as in Supertext's Webhooks section. There is no wildcard: list each one."""

    AI_FILE_COMPLETED: Final = "translation.ai_file.completed"
    """An AI file translation finished. ``data``: ``file_id``."""
    AI_FILE_FAILED: Final = "translation.ai_file.failed"
    """An AI file translation failed. ``data``: ``file_id``, ``error``."""
    FUSED_TEXT_COMPLETED: Final = "translation.fused_text.completed"
    """A human-reviewed text (``order_fused_text``) was delivered. ``data``: ``translation_id``."""
    FUSED_FILE_COMPLETED: Final = "translation.fused_file.completed"
    """A human-reviewed document (``order_fused_file``) was delivered. ``data``: ``translation_id``."""
    FUSED_FILE_FAILED: Final = "translation.fused_file.failed"
    """A human-reviewed document failed. ``data``: ``translation_id``, ``error`` (generic: see the status)."""
    WALLET_LOW_BALANCE: Final = "wallet.low_balance"
    WALLET_TOPPED_UP: Final = "wallet.topped_up"
    INVOICE_ISSUED: Final = "invoice.issued"
    SUBSCRIPTION_PAYMENT_FAILED: Final = "subscription.payment_failed"
    SUBSCRIPTION_PAYMENT_RECOVERED: Final = "subscription.payment_recovered"
    API_KEY_EXPIRING: Final = "api_key.expiring"
    API_KEY_REVOKED: Final = "api_key.revoked"


WEBHOOK_TEST_EVENT_TYPE: Final = "webhook.test"
"""What ``test_webhook`` sends. Not subscribable."""

_BASE64 = re.compile(r"[A-Za-z0-9+/]*={0,2}")


@dataclass(frozen=True)
class WebhookEvent:
    """A verified event. ``id`` is the ``webhook-id`` header: de-duplicate on it (delivery is at least once)."""

    id: str
    type: str
    timestamp: str
    data: dict[str, Any] = field(default_factory=dict)


def _invalid() -> SupertextError:
    return SupertextError(ErrorCode.INVALID_WEBHOOK)


def _header(headers: Mapping[str, str], name: str) -> str | None:
    for key, value in headers.items():
        if key.lower() == name:
            return value
    return None


def verify_webhook(
    secret: str, headers: Mapping[str, str], raw_body: str | bytes, now: float | None = None
) -> WebhookEvent:
    """Verifies a webhook request and returns its event; raises ``SupertextError(invalid_webhook)`` otherwise.

    Pass the raw body as received (bytes, or a str that is encoded as UTF-8), before any JSON parsing.
    """
    encoded = (secret or "")[len("whsec_") :] if (secret or "").startswith("whsec_") else (secret or "")
    if not encoded or len(encoded) % 4 or not _BASE64.fullmatch(encoded):
        raise _invalid()
    try:
        key = base64.b64decode(encoded, validate=True)
    except (binascii.Error, ValueError):
        raise _invalid() from None
    if not key:
        raise _invalid()
    webhook_id = _header(headers, "webhook-id")
    timestamp = _header(headers, "webhook-timestamp")
    signatures = _header(headers, "webhook-signature")
    if not webhook_id or not timestamp or not signatures or not timestamp.isascii() or not timestamp.isdigit():
        raise _invalid()
    current = time.time() if now is None else now
    if abs(current - int(timestamp)) > WEBHOOK_TOLERANCE_SECONDS:
        raise _invalid()
    body = raw_body if isinstance(raw_body, bytes) else raw_body.encode("utf-8")
    signed = webhook_id.encode("utf-8") + b"." + timestamp.encode("ascii") + b"." + body
    expected = base64.b64encode(hmac.new(key, signed, hashlib.sha256).digest()).decode("ascii")
    matched = False
    for entry in signatures.split(" "):
        version, _, signature = entry.partition(",")
        if version == "v1" and signature and hmac.compare_digest(signature.encode(), expected.encode()):
            matched = True
    if not matched:
        raise _invalid()
    try:
        data = json.loads(body.decode("utf-8"))
    except (ValueError, UnicodeDecodeError):
        raise _invalid() from None
    if (
        not isinstance(data, dict)
        or not isinstance(data.get("type"), str)
        or not isinstance(data.get("timestamp"), str)
    ):
        raise _invalid()
    payload = data.get("data")
    return WebhookEvent(webhook_id, data["type"], data["timestamp"], payload if isinstance(payload, dict) else {})
