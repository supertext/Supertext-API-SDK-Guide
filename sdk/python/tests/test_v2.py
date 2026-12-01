"""API v2: the shared vectors in spec/v2/ and the client against a scripted transport."""

from __future__ import annotations

import json
from collections.abc import Callable
from typing import Any

import pytest
from conftest import spec as _spec

from supertext import v2
from supertext.v2 import HttpRequest, HttpResponse, SupertextClient, SupertextError


def spec(name: str) -> Any:
    return _spec("v2/" + name)


def code_of(fn: Callable[[], object]) -> str:
    with pytest.raises(SupertextError) as info:
        fn()
    return info.value.code


@pytest.mark.parametrize("case", spec("auth-header.json")["cases"], ids=lambda c: repr(c["apiKey"]))
def test_auth_header(case: dict[str, Any]) -> None:
    if "error" in case:
        assert code_of(lambda: v2.auth_header(case["apiKey"])) == case["error"]
    else:
        assert v2.auth_header(case["apiKey"]) == case["header"]


@pytest.mark.parametrize("case", spec("errors.json")["http"], ids=lambda c: f"{c['status']}")
def test_errors(case: dict[str, Any]) -> None:
    e = v2.error_for_response(case["status"], case["body"])
    assert (e.code, e.status, e.api_error_code, e.error_id, e.reason, e.detail) == (
        case["code"],
        case["status"],
        case["apiErrorCode"],
        case["errorId"],
        case["reason"],
        case["detail"],
    )


@pytest.mark.parametrize("case", spec("errors.json")["fileStatus"], ids=lambda c: f"{c['kind']}-{c['status']}")
def test_status_values(case: dict[str, Any]) -> None:
    e = v2.error_for_status_value(case["kind"], case["status"], case["error"])
    assert (e.code if e else None, e.detail if e else None) == (case["code"], case["detail"])


def test_batching_default() -> None:
    assert spec("batching.json")["defaultMaxCharacters"] == v2.DEFAULT_MAX_TEXT_CHARACTERS


@pytest.mark.parametrize("case", spec("batching.json")["cases"], ids=lambda c: c["name"])
def test_batching(case: dict[str, Any]) -> None:
    segments = {s["key"]: v2.Segment(s["text"], s["html"]) for s in case["segments"]}
    plan = [{"kind": r.kind, "keys": r.keys} for r in v2.plan_requests(segments, case["maxCharacters"])]
    assert plan == case["batches"]


@pytest.mark.parametrize("case", spec("webhooks.json")["cases"], ids=lambda c: c["name"])
def test_webhooks(case: dict[str, Any]) -> None:
    if "error" in case:
        assert (
            code_of(lambda: v2.verify_webhook(case["secret"], case["headers"], case["body"], case["now"]))
            == case["error"]
        )
    else:
        event = v2.verify_webhook(case["secret"], case["headers"], case["body"], case["now"])
        assert {"id": event.id, "type": event.type, "timestamp": event.timestamp, "data": event.data} == case["event"]
        assert v2.verify_webhook(case["secret"], case["headers"], case["body"].encode(), case["now"]) == event


@pytest.mark.parametrize("case", spec("api-key-check.json")["fingerprint"], ids=lambda c: repr(c["apiKey"]))
def test_fingerprint(case: dict[str, Any]) -> None:
    assert v2.api_key_fingerprint(case["apiKey"]) == case["fingerprint"]


@pytest.mark.parametrize("case", spec("api-key-check.json")["apiKeyCheck"], ids=lambda c: json.dumps(c["answer"])[:40])
def test_key_check(case: dict[str, Any]) -> None:
    urls: list[str] = []

    def transport(request: HttpRequest) -> HttpResponse:
        urls.append(request.url)
        if case["answer"].get("transportError"):
            raise OSError("down")
        return HttpResponse(case["answer"]["status"], case["answer"]["body"].encode())

    check = SupertextClient("st_live_abc123", transport=transport, now=lambda: 1793491200).check_api_key()
    assert (check.status, check.http_status, check.error_code) == (
        case["status"],
        case["httpStatus"],
        case["errorCode"],
    )
    assert check.fingerprint == v2.api_key_fingerprint("st_live_abc123")
    assert urls == ["https://api-platform.supertext.com/v1/account"]


class Script:
    def __init__(self, *answers: HttpResponse | Callable[[HttpRequest], HttpResponse]) -> None:
        self.answers = list(answers)
        self.requests: list[HttpRequest] = []

    def __call__(self, request: HttpRequest) -> HttpResponse:
        self.requests.append(request)
        answer = self.answers.pop(0)
        return answer(request) if callable(answer) else answer

    def paths(self) -> list[str]:
        return [f"{r.method} {r.url.removeprefix(v2.LIVE_BASE_URL)}" for r in self.requests]


def js(value: object, status: int = 200, headers: dict[str, str] | None = None) -> HttpResponse:
    return HttpResponse(status, json.dumps(value).encode(), {k.lower(): v for k, v in (headers or {}).items()})


def body(request: HttpRequest) -> Any:
    return json.loads(request.body or b"")


def test_translate_text() -> None:
    t = Script(
        js(
            {
                "request_id": "r1",
                "detected_source_lang": "en",
                "translated_text": ["Hallo"],
                "enforced_terms": {"shop": "Laden"},
            }
        )
    )
    out = SupertextClient(" Bearer st_live_k ", transport=t).translate_text(
        ["Hello"], "de-CH", "en", "more", {"shop": "Laden"}, "html"
    )
    assert out == v2.TextTranslation(["Hallo"], "en", {"shop": "Laden"}, "r1")
    assert t.requests[0].headers["Authorization"] == "Bearer st_live_k"
    assert body(t.requests[0]) == {
        "text": ["Hello"],
        "target_lang": "de-CH",
        "source_lang": "en",
        "politeness": "more",
        "glossary": {"shop": "Laden"},
        "tag_handling": "html",
    }


def test_wrong_count_is_incomplete() -> None:
    t = Script(js({"translated_text": ["one"]}))
    assert (
        code_of(lambda: SupertextClient("k", transport=t).translate_text(["a", "b"], "de-CH")) == "incomplete_response"
    )


def test_retry_then_problem() -> None:
    waits: list[float] = []
    t = Script(
        js({"code": "rate_limited"}, 429, {"Retry-After": "2"}),
        js({"code": "payment_required", "detail": "Top up.", "error_id": "e1", "reason": "insufficient_credit"}, 402),
    )
    with pytest.raises(SupertextError) as info:
        SupertextClient("k", transport=t, sleep=waits.append).translate_text(["a"], "de-CH")
    assert (info.value.code, info.value.reason, info.value.error_id, info.value.detail) == (
        "insufficient_credit",
        "insufficient_credit",
        "e1",
        "Top up.",
    )
    assert waits == [2.0]


def test_key_never_in_messages() -> None:
    t = Script(HttpResponse(401, b"bad key st_live_secret123"))
    with pytest.raises(SupertextError) as info:
        SupertextClient("st_live_secret123", transport=t).get_account()
    assert "st_live_secret123" not in str(info.value) and info.value.detail == "bad key ***"
    assert "st_live_secret123" not in repr(SupertextClient("st_live_secret123"))


def test_translate_texts_text_html_and_file() -> None:
    t = Script(
        lambda r: js({"translated_text": [f"T:{x}" for x in body(r)["text"]]}),
        lambda r: js({"translated_text": [f"H:{x}" for x in body(r)["text"]]}),
        js({"file_id": "f1"}, 202),
        js({"status": "done"}),
        HttpResponse(
            200, b'<div data-st-id="0">LONG</div>\n', {"content-disposition": 'attachment; filename="c.html"'}
        ),
        js({"status": "deleted"}),
    )
    out = SupertextClient("k", transport=t, sleep=lambda s: None).translate_texts(
        {"a": "one", "b": v2.Segment("<b>two</b>", True), "c": " ", "d": "long text here"}, "de-CH", max_characters=10
    )
    assert out == {"a": "T:one", "b": "H:<b>two</b>", "c": " ", "d": "LONG"}
    assert t.paths() == [
        "POST translate/ai/text",
        "POST translate/ai/text",
        "POST translate/ai/file",
        "GET translate/ai/file/f1/status",
        "GET translate/ai/file/f1/translation",
        "DELETE translate/ai/file/f1",
    ]
    assert "tag_handling" not in body(t.requests[0]) and body(t.requests[1])["tag_handling"] == "html"
    assert b"Content-Type: text/html\r\n" in (t.requests[2].body or b"")


def test_failed_file_deletes() -> None:
    t = Script(
        js({"file_id": "f1"}, 202), js({"status": "translating"}), js({"status": "error", "error": "Corrupt."}), js({})
    )
    with pytest.raises(SupertextError) as info:
        SupertextClient("k", transport=t, sleep=lambda s: None).translate_file(
            b"\x01\x02", "a.docx", "fr-CH", glossary={"a": "b"}, use_ocr=False
        )
    assert (info.value.code, info.value.detail) == ("translation_error", "Corrupt.")
    assert t.requests[-1].method == "DELETE"
    upload = t.requests[0].body or b""
    assert (
        b"wordprocessingml.document" in upload
        and b'name="glossary"\r\n\r\n{"a":"b"}' in upload
        and b'name="use_ocr"\r\n\r\nfalse' in upload
    )


def test_webhook_event_types() -> None:
    s = spec("webhooks.json")
    names = {k: v for k, v in vars(v2.WebhookEventTypes).items() if k.isupper()}
    assert names == s["eventTypes"]
    assert s["testEventType"]["WEBHOOK_TEST"] == v2.WEBHOOK_TEST_EVENT_TYPE


def test_fused_file() -> None:
    page = b'<html><body><p data-st-id="1">Hello</p></body></html>'
    t = Script(
        js({"translation_id": "ff-1", "briefing_applied": False, "service_label": "Verification"}, 202),
        js({"status": "in_progress", "estimated_duration_left_in_seconds": 0}),
        js({"status": "failed", "error": "The document held no text."}),
        js({"status": "in_progress"}, 202),
        HttpResponse(
            200,
            b'<html><body><p data-st-id="1">Hallo</p></body></html>',
            {"content-type": "text/html", "content-disposition": "attachment; filename*=UTF-8''seite-de.html"},
        ),
        js(
            {
                "prices": {"chf": 40},
                "estimated_duration_in_seconds": 14400,
                "word_count": 120,
                "character_count": 700,
                "briefing_applied": True,
                "service_label": "Optimisation",
            }
        ),
    )
    c = SupertextClient("k", transport=t)
    order = c.order_fused_file(page, "page.html", "en", "de-CH", politeness="more", use_ocr=False)
    assert order == v2.FusedOrder("ff-1", False, "Verification", None)
    upload = t.requests[0].body or b""
    assert t.requests[0].url.endswith("/translate/fused/file")
    for part in (
        b'name="source_lang"\r\n\r\nen',
        b'name="target_lang"\r\n\r\nde-CH',
        b'name="politeness"\r\n\r\nmore',
        b'name="use_ocr"\r\n\r\nfalse',
        b'filename="page.html"\r\nContent-Type: text/html',
    ):
        assert part in upload
    assert b'name="briefing"' not in upload
    assert c.get_fused_file_status("ff-1") == v2.FusedStatus("in_progress", None, 0, None)
    assert t.requests[1].url.endswith("/translate/fused/file/ff-1/status")
    failed = c.get_fused_file_status("ff-1")
    assert (failed.status, failed.error) == ("failed", "The document held no text.")
    assert c.download_fused_file("ff-1") is None
    file = c.download_fused_file("ff-1")
    assert t.requests[4].url.endswith("/translate/fused/file/ff-1/translation")
    assert file is not None and file.filename == "seite-de.html" and b"Hallo" in file.content
    q = c.quote_fused_file(page, "page.html", "en", "de-CH", briefing="Formal, for customers")
    assert (q.prices, q.estimated_duration_seconds, q.word_count, q.character_count, q.briefing_applied) == (
        {"chf": 40},
        14400,
        120,
        700,
        True,
    )
    assert t.requests[5].url.endswith("/translate/fused/file/quote")
    assert b'name="briefing"\r\n\r\nFormal, for customers' in (t.requests[5].body or b"")


def test_fused_file_needs_both_languages() -> None:
    t = Script()
    assert (
        code_of(lambda: SupertextClient("k", transport=t).order_fused_file(b"x", "a.html", "", "de-CH"))
        == "unsupported_language"
    )
    assert t.requests == []


def test_not_ready_is_none() -> None:
    t = Script(
        js({"status": "in_progress"}, 202), js({"status": "in_progress"}, 202), js({"translated_text": "Geprüft"})
    )
    client = SupertextClient("k", transport=t)
    assert (
        client.download_file("x") is None
        and client.get_fused_text("t") is None
        and client.get_fused_text("t") == "Geprüft"
    )


def test_fused_order() -> None:
    t = Script(
        js({"translation_id": "u-1", "briefing_applied": True, "service_label": "Optimisation", "request_id": "r"}, 202)
    )
    order = SupertextClient("k", transport=t).order_fused_text(
        "Hello", "en", "de-CH", briefing="Friendly", idempotency_key="idem-1"
    )
    assert order == v2.FusedOrder("u-1", True, "Optimisation", "r")
    assert t.requests[0].headers["Idempotency-Key"] == "idem-1"
    assert body(t.requests[0]) == {"text": "Hello", "source_lang": "en", "target_lang": "de-CH", "briefing": "Friendly"}


def test_account_features_detection_quotes() -> None:
    t = Script(
        js(
            {
                "workspace_id": "w",
                "workspace_name": "W",
                "api_key_name": "CMS",
                "api_key_prefix": "st",
                "api_key_expires_at": "2027",
            }
        ),
        js(
            {
                "supported_features": [
                    {"source_lang": "en", "target_lang": "de-CH", "features": ["supports_politeness"]},
                    {"bad": 1},
                ]
            }
        ),
        js({"detected_languages": [{"lang_code": "en", "confidence": 0.9, "supports_translation": True}]}),
        js({"character_count": 5, "prices": {"chf": 0.0001, "bad": "x"}}),
        js(
            {
                "prices": {"chf": 12.5},
                "estimated_duration_in_seconds": 3600,
                "word_count": 10,
                "briefing_applied": False,
                "service_label": "Verification",
            }
        ),
    )
    c = SupertextClient("k", transport=t)
    assert c.get_account().workspace_name == "W"
    assert c.get_features("en", "de-CH") == [v2.FeatureSupport("en", "de-CH", ("supports_politeness",))]
    assert t.requests[1].url.endswith("features?source_lang=en&target_lang=de-CH")
    assert c.detect_language("Hello") == [v2.DetectedLanguage("en", 0.9, True)]
    assert c.quote_text(["Hello"], "de-CH") == v2.Quote(5, {"chf": 0.0001})
    q = c.quote_fused_text("Hello", "en", "de-CH")
    assert (q.prices, q.word_count, q.character_count, q.briefing_applied) == ({"chf": 12.5}, 10, None, False)


def test_webhooks_crud() -> None:
    hook: dict[str, Any] = {
        "id": "h1",
        "url": "https://cms.example/hook",
        "event_types": ["translation.ai_file.completed"],
        "description": None,
        "status": "active",
        "disabled_reason": None,
        "created_at": "2026",
        "last_delivery_at": None,
        "last_failure_at": None,
        "last_failure_reason": None,
        "consecutive_failures": 0,
    }
    t = Script(
        js({**hook, "secret": "whsec_abc"}, 201),
        js({"items": [hook]}),
        js(hook),
        HttpResponse(204),
        js({"delivered": True, "status_code": 200, "error": None, "duration_ms": 42}),
    )
    c = SupertextClient("k", transport=t)
    created = c.create_webhook(hook["url"], hook["event_types"])
    assert created.secret == "whsec_abc" and "whsec_abc" not in repr(created)
    assert body(t.requests[0]) == {"url": hook["url"], "event_types": hook["event_types"]}
    assert len(c.list_webhooks()) == 1 and c.list_webhooks is not None
    c.update_webhook("h1", enabled=True, description=None)
    assert body(t.requests[2]) == {"description": None, "enabled": True} and t.requests[2].method == "PATCH"
    c.delete_webhook("h1")
    assert c.test_webhook("h1") == v2.WebhookTestResult(True, 200, None, 42)


def test_blank_target_or_key_sends_nothing() -> None:
    def never(request: HttpRequest) -> HttpResponse:
        raise AssertionError("no request expected")

    assert (
        code_of(lambda: SupertextClient("k", transport=never).translate_texts({"a": "x"}, " "))
        == "unsupported_language"
    )
    assert code_of(lambda: SupertextClient(" ", transport=never).get_account()) == "missing_api_key"


def test_filename_from() -> None:
    assert v2.filename_from('attachment; filename="a b.docx"') == "a b.docx"
    assert v2.filename_from("attachment; filename=x.pdf; filename*=UTF-8''Z%C3%BCrich.docx") == "Zürich.docx"
    assert v2.filename_from(None) is None
