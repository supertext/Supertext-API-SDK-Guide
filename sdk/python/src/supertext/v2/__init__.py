"""Supertext API v2: the Supertext platform API (https://api-platform.supertext.com/v1, workspace keys
sent as ``Bearer st_live_…``). Text translation in one request, AI file translation, language detection,
human review, quotes, the account and webhooks. Lives next to :mod:`supertext.v1` (the AI file
translation API), so integrations move at their own pace.

    from supertext import v2

    client = v2.SupertextClient(api_key)
    texts = client.translate_texts({"title": "Hello", "body": v2.Segment("<p>Hi</p>", html=True)}, "de-CH")

Keys: workspace admins create them in the Supertext workspace under API keys.
"""

from ..transport import HttpRequest, HttpResponse, Transport, UrllibTransport
from ..v1.api_key_check import KEY_CHECK_TIMEOUT, ApiKeyCheck, ApiKeyCheckStatus
from ..v1.html_document import HtmlDocument, Segment
from .client import (
    DEFAULT_MAX_TEXT_CHARACTERS,
    LIVE_BASE_URL,
    Account,
    DetectedLanguage,
    DownloadedFile,
    FeatureSupport,
    FileContent,
    FileStatus,
    FusedOrder,
    FusedQuote,
    FusedStatus,
    PlannedRequest,
    Politeness,
    Quote,
    SupertextClient,
    TagHandling,
    TextTranslation,
    Webhook,
    WebhookTestResult,
    api_key_fingerprint,
    auth_header,
    content_type_for,
    filename_from,
    key_check_from_error,
    plan_requests,
)
from .errors import ErrorCode, SupertextError, error_for_response, error_for_status_value
from .webhooks import (
    WEBHOOK_TEST_EVENT_TYPE,
    WEBHOOK_TOLERANCE_SECONDS,
    WebhookEvent,
    WebhookEventTypes,
    verify_webhook,
)

__all__ = [
    "DEFAULT_MAX_TEXT_CHARACTERS",
    "KEY_CHECK_TIMEOUT",
    "LIVE_BASE_URL",
    "WEBHOOK_TEST_EVENT_TYPE",
    "WEBHOOK_TOLERANCE_SECONDS",
    "Account",
    "ApiKeyCheck",
    "ApiKeyCheckStatus",
    "DetectedLanguage",
    "DownloadedFile",
    "ErrorCode",
    "FeatureSupport",
    "FileContent",
    "FileStatus",
    "FusedOrder",
    "FusedQuote",
    "FusedStatus",
    "HtmlDocument",
    "HttpRequest",
    "HttpResponse",
    "PlannedRequest",
    "Politeness",
    "Quote",
    "Segment",
    "SupertextClient",
    "SupertextError",
    "TagHandling",
    "TextTranslation",
    "Transport",
    "UrllibTransport",
    "Webhook",
    "WebhookEvent",
    "WebhookEventTypes",
    "WebhookTestResult",
    "api_key_fingerprint",
    "auth_header",
    "content_type_for",
    "error_for_response",
    "error_for_status_value",
    "filename_from",
    "key_check_from_error",
    "plan_requests",
    "verify_webhook",
]
