package com.supertext.sdk.v2;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.supertext.sdk.Transport;
import com.supertext.sdk.v1.ApiKeyCheck;
import com.supertext.sdk.v1.Politeness;
import com.supertext.sdk.v1.Segment;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/** API v2: the shared vectors in spec/v2/ and the client against a scripted transport. */
class V2Test {

    private static final String BASE = "https://api-platform.supertext.com/v1/";

    @SuppressWarnings("unchecked")
    private static Map<String, Object> spec(String name) {
        try {
            String dir = System.getProperty("supertext.spec.dir", "../../spec");
            return (Map<String, Object>) Json.parse(new String(Files.readAllBytes(Paths.get(dir, "v2", name)), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> cases(Map<String, Object> spec, String key) {
        return (List<Map<String, Object>>) spec.get(key);
    }

    private static String codeOf(Runnable run) {
        return assertThrows(SupertextException.class, run::run).getCode().value();
    }

    private static Integer integer(Object v) {
        return v == null ? null : ((Number) v).intValue();
    }

    @TestFactory
    Stream<DynamicTest> authHeader() {
        return cases(spec("auth-header.json"), "cases").stream().map(c -> DynamicTest.dynamicTest("key \"" + c.get("apiKey") + "\"", () -> {
            String key = (String) c.get("apiKey");
            if (c.containsKey("error")) {
                assertEquals(c.get("error"), codeOf(() -> SupertextClient.authHeader(key)));
            } else {
                assertEquals(c.get("header"), SupertextClient.authHeader(key));
            }
        }));
    }

    @TestFactory
    Stream<DynamicTest> errors() {
        return cases(spec("errors.json"), "http").stream().map(c -> DynamicTest.dynamicTest(c.get("status") + " " + c.get("code"), () -> {
            SupertextException e = SupertextException.forResponse(integer(c.get("status")), (String) c.get("body"));
            assertEquals(c.get("code"), e.getCode().value());
            assertEquals(integer(c.get("status")), e.getStatus());
            assertEquals(c.get("apiErrorCode"), e.getApiErrorCode());
            assertEquals(c.get("errorId"), e.getErrorId());
            assertEquals(c.get("reason"), e.getReason());
            assertEquals(c.get("detail"), e.getDetail());
        }));
    }

    @TestFactory
    Stream<DynamicTest> statusValues() {
        return cases(spec("errors.json"), "fileStatus").stream().map(c -> DynamicTest.dynamicTest(c.get("kind") + " " + c.get("status"), () -> {
            SupertextException e = SupertextException.forStatusValue((String) c.get("kind"), (String) c.get("status"), (String) c.get("error"));
            assertEquals(c.get("code"), e == null ? null : e.getCode().value());
            assertEquals(c.get("detail"), e == null ? null : e.getDetail());
        }));
    }

    @TestFactory
    Stream<DynamicTest> batching() {
        Map<String, Object> s = spec("batching.json");
        assertEquals(SupertextClient.DEFAULT_MAX_TEXT_CHARACTERS, integer(s.get("defaultMaxCharacters")));
        return cases(s, "cases").stream().map(c -> DynamicTest.dynamicTest((String) c.get("name"), () -> {
            Map<String, Segment> segments = new LinkedHashMap<>();
            for (Map<String, Object> seg : cases(c, "segments")) {
                segments.put((String) seg.get("key"), new Segment((String) seg.get("text"), Boolean.TRUE.equals(seg.get("html"))));
            }
            List<Map<String, Object>> plan = new ArrayList<>();
            for (PlannedRequest r : SupertextClient.planRequests(segments, integer(c.get("maxCharacters")))) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("kind", r.getKind());
                m.put("keys", r.getKeys());
                plan.add(m);
            }
            assertEquals(c.get("batches"), plan);
        }));
    }

    @TestFactory
    Stream<DynamicTest> webhooks() {
        return cases(spec("webhooks.json"), "cases").stream().map(c -> DynamicTest.dynamicTest((String) c.get("name"), () -> {
            @SuppressWarnings("unchecked")
            Map<String, String> headers = (Map<String, String>) c.get("headers");
            Instant now = Instant.ofEpochSecond(((Number) c.get("now")).longValue());
            if (c.containsKey("error")) {
                assertEquals(c.get("error"), codeOf(() -> Webhooks.verify((String) c.get("secret"), headers, (String) c.get("body"), now)));
            } else {
                WebhookEvent e = Webhooks.verify((String) c.get("secret"), headers, (String) c.get("body"), now);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", e.getId());
                m.put("type", e.getType());
                m.put("timestamp", e.getTimestamp());
                m.put("data", e.getData());
                assertEquals(c.get("event"), m);
            }
        }));
    }

    @TestFactory
    Stream<DynamicTest> keyCheck() {
        Map<String, Object> s = spec("api-key-check.json");
        for (Map<String, Object> c : cases(s, "fingerprint")) {
            assertEquals(c.get("fingerprint"), SupertextClient.fingerprint((String) c.get("apiKey")));
        }
        return cases(s, "apiKeyCheck").stream().map(c -> DynamicTest.dynamicTest(String.valueOf(c.get("status")), () -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> answer = (Map<String, Object>) c.get("answer");
            Fake fake = new Fake();
            if (answer.containsKey("transportError")) {
                fake.fail(new IOException("down"));
            } else {
                fake.answer(integer(answer.get("status")), (String) answer.get("body"));
            }
            ApiKeyCheck check = client(fake, "st_live_abc123").checkApiKey();
            assertEquals(c.get("status"), check.getStatus().value());
            assertEquals(integer(c.get("httpStatus")), check.getHttpStatus());
            assertEquals(c.get("errorCode"), check.getErrorCode());
            assertEquals(SupertextClient.fingerprint("st_live_abc123"), check.getFingerprint());
            assertEquals(Collections.singletonList("GET account"), fake.calls());
        }));
    }

    // ---- client

    private static final class Fake implements Transport {
        final List<Request> requests = new ArrayList<>();
        private final Deque<Object> answers = new ArrayDeque<>();

        Fake answer(int status, String body) {
            answers.add(new Response(status, Collections.emptyMap(), body));
            return this;
        }

        Fake answer(int status, String body, Map<String, String> headers) {
            answers.add(new Response(status, headers, body));
            return this;
        }

        Fake answer(Function<Request, Response> handler) {
            answers.add(handler);
            return this;
        }

        Fake fail(IOException error) {
            answers.add(error);
            return this;
        }

        @Override
        @SuppressWarnings("unchecked")
        public Response send(Request request) throws IOException {
            requests.add(request);
            Object next = answers.poll();
            if (next == null) {
                throw new AssertionError("unexpected request " + request.getMethod() + " " + request.getUri());
            }
            if (next instanceof IOException) {
                throw (IOException) next;
            }
            if (next instanceof Function) {
                return ((Function<Request, Response>) next).apply(request);
            }
            return (Response) next;
        }

        List<String> calls() {
            List<String> out = new ArrayList<>();
            for (Request r : requests) {
                out.add(r.getMethod() + " " + r.getUri().toString().substring(BASE.length()));
            }
            return out;
        }

        String body(int i) {
            return new String(requests.get(i).getBody(), StandardCharsets.UTF_8);
        }
    }

    private static SupertextClient client(Fake fake, String key) {
        return SupertextClient.builder(key).transport(fake).sleeper(d -> { })
                .wallClock(Clock.fixed(Instant.parse("2026-11-01T00:00:00Z"), ZoneOffset.UTC)).build();
    }

    @Test
    void translateText() throws Exception {
        Fake fake = new Fake().answer(200, "{\"request_id\":\"r1\",\"detected_source_lang\":\"en\",\"translated_text\":[\"Hallo\"],\"enforced_terms\":{\"shop\":\"Laden\"}}");
        TextTranslation r = client(fake, " Bearer st_live_k ").translateText(Collections.singletonList("Hello"), "de-CH", "en", Politeness.MORE,
                Collections.singletonMap("shop", "Laden"), SupertextClient.TagHandling.HTML);
        assertEquals(new TextTranslation(Collections.singletonList("Hallo"), "en", Collections.singletonMap("shop", "Laden"), "r1"), r);
        assertEquals("Bearer st_live_k", fake.requests.get(0).getHeaders().get("Authorization"));
        assertEquals("application/json", fake.requests.get(0).getHeaders().get("Content-Type"));
        assertEquals("{\"text\":[\"Hello\"],\"target_lang\":\"de-CH\",\"source_lang\":\"en\",\"politeness\":\"more\",\"glossary\":{\"shop\":\"Laden\"},\"tag_handling\":\"html\"}", fake.body(0));
        Fake wrong = new Fake().answer(200, "{\"translated_text\":[\"x\"]}");
        assertEquals("incomplete_response", codeOf(() -> {
            try {
                client(wrong, "k").translateText(Arrays.asList("a", "b"), "de-CH", null, Politeness.DEFAULT, null, SupertextClient.TagHandling.NONE);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }));
    }

    @Test
    void retriesThenProblemAndNeverLeaksTheKey() throws Exception {
        List<Duration> waits = new ArrayList<>();
        Fake fake = new Fake().answer(429, "{\"code\":\"rate_limited\"}", Collections.singletonMap("Retry-After", "2"))
                .answer(402, "{\"code\":\"payment_required\",\"detail\":\"Top up.\",\"error_id\":\"e1\",\"reason\":\"insufficient_credit\"}");
        SupertextClient c = SupertextClient.builder("k").transport(fake).sleeper(waits::add).build();
        SupertextException e = assertThrows(SupertextException.class,
                () -> c.translateText(Collections.singletonList("a"), "de-CH", null, Politeness.DEFAULT, null, SupertextClient.TagHandling.NONE));
        assertEquals(Arrays.asList("insufficient_credit", "insufficient_credit", "e1", "Top up."), Arrays.asList(e.getCode().value(), e.getReason(), e.getErrorId(), e.getDetail()));
        assertEquals(Collections.singletonList(Duration.ofSeconds(2)), waits);

        Fake leak = new Fake().answer(401, "bad key st_live_secret123");
        SupertextException e2 = assertThrows(SupertextException.class, () -> client(leak, "st_live_secret123").getAccount());
        assertFalse(e2.getMessage().contains("st_live_secret123"));
        assertEquals("bad key ***", e2.getDetail());
        assertFalse(client(leak, "st_live_secret123").toString().contains("st_live_secret123"));
    }

    @Test
    void translateTextsUsesTextHtmlAndFile() throws Exception {
        Fake fake = new Fake()
                .answer(r -> new Transport.Response(200, Collections.emptyMap(), "{\"translated_text\":[\"T:one\"]}"))
                .answer(r -> new Transport.Response(200, Collections.emptyMap(), "{\"translated_text\":[\"H:<b>two</b>\"]}"))
                .answer(202, "{\"file_id\":\"f1\"}")
                .answer(200, "{\"status\":\"done\"}")
                .answer(200, "<div data-st-id=\"0\">LONG</div>\n", Collections.singletonMap("Content-Disposition", "attachment; filename=\"c.html\""))
                .answer(200, "{\"status\":\"deleted\"}");
        Map<String, Segment> segments = new LinkedHashMap<>();
        segments.put("a", Segment.text("one"));
        segments.put("b", Segment.html("<b>two</b>"));
        segments.put("c", Segment.text(" "));
        segments.put("d", Segment.text("long text here"));
        Map<String, String> out = client(fake, "k").translateTexts(segments, "de-CH", null, Politeness.DEFAULT, null, 10);
        assertEquals(Arrays.asList("a", "b", "c", "d"), new ArrayList<>(out.keySet()));
        assertEquals(Arrays.asList("T:one", "H:<b>two</b>", " ", "LONG"), new ArrayList<>(out.values()));
        assertEquals(Arrays.asList("POST translate/ai/text", "POST translate/ai/text", "POST translate/ai/file", "GET translate/ai/file/f1/status",
                "GET translate/ai/file/f1/translation", "DELETE translate/ai/file/f1"), fake.calls());
        assertFalse(fake.body(0).contains("tag_handling"));
        assertTrue(fake.body(1).contains("\"tag_handling\":\"html\""));
        assertTrue(fake.body(2).contains("Content-Type: text/html\r\n"));
    }

    @Test
    void failedFileDeletesAndBinaryDownloads() throws Exception {
        Fake fake = new Fake().answer(202, "{\"file_id\":\"f1\"}").answer(200, "{\"status\":\"translating\"}")
                .answer(200, "{\"status\":\"error\",\"error\":\"Corrupt.\"}").answer(200, "{}");
        SupertextException e = assertThrows(SupertextException.class, () -> client(fake, "k").translateFile(new byte[] {1, 2}, "a.docx", "fr-CH", null,
                Politeness.DEFAULT, Collections.singletonMap("a", "b"), false));
        assertEquals(Arrays.asList("translation_error", "Corrupt."), Arrays.asList(e.getCode().value(), e.getDetail()));
        assertEquals("DELETE", fake.requests.get(3).getMethod());
        assertTrue(fake.body(0).contains("wordprocessingml.document"));
        assertTrue(fake.body(0).contains("name=\"glossary\"\r\n\r\n{\"a\":\"b\"}"));
        assertTrue(fake.body(0).contains("name=\"use_ocr\"\r\n\r\nfalse"));

        byte[] docx = {80, 75, 3, 4, (byte) 0xff, (byte) 0xfe, 0};
        Fake binary = new Fake().answer(r -> new Transport.Response(200, Collections.singletonMap("Content-Disposition", "attachment; filename=\"a.fr-CH.docx\""), docx));
        DownloadedFile file = client(binary, "k").downloadFile("f1");
        assertArrayEquals(docx, file.getContent());
        assertEquals("a.fr-CH.docx", file.getFileName());
    }

    @Test
    void notReadyFusedFeaturesDetectionQuotes() throws Exception {
        Fake fake = new Fake()
                .answer(202, "{\"status\":\"in_progress\"}")
                .answer(202, "{\"status\":\"in_progress\"}")
                .answer(200, "{\"translated_text\":\"Geprüft\"}")
                .answer(202, "{\"translation_id\":\"u-1\",\"briefing_applied\":true,\"service_label\":\"Optimisation\",\"request_id\":\"r\"}")
                .answer(200, "{\"supported_features\":[{\"source_lang\":\"en\",\"target_lang\":\"de-CH\",\"features\":[\"supports_politeness\"]},{\"bad\":1}]}")
                .answer(200, "{\"detected_languages\":[{\"lang_code\":\"en\",\"confidence\":0.9,\"supports_translation\":true}]}")
                .answer(200, "{\"character_count\":5,\"prices\":{\"chf\":0.0001,\"bad\":\"x\"}}");
        SupertextClient c = client(fake, "k");
        assertNull(c.downloadFile("x"));
        assertNull(c.getFusedText("t"));
        assertEquals("Geprüft", c.getFusedText("t"));
        assertEquals(new FusedOrder("u-1", true, "Optimisation", "r"), c.orderFusedText("Hello", "en", "de-CH", Politeness.DEFAULT, "Friendly", "idem-1"));
        assertEquals("idem-1", fake.requests.get(3).getHeaders().get("Idempotency-Key"));
        assertEquals("{\"text\":\"Hello\",\"source_lang\":\"en\",\"target_lang\":\"de-CH\",\"briefing\":\"Friendly\"}", fake.body(3));
        assertEquals(Collections.singletonList(new FeatureSupport("en", "de-CH", Collections.singletonList("supports_politeness"))), c.getFeatures("en", "de-CH"));
        assertEquals(BASE + "features?source_lang=en&target_lang=de-CH", fake.requests.get(4).getUri().toString());
        assertEquals(Collections.singletonList(new DetectedLanguage("en", 0.9, true)), c.detectLanguage("Hello"));
        assertEquals(new Quote(5, Collections.singletonMap("chf", 0.0001)), c.quoteText(Collections.singletonList("Hello"), "de-CH", null, Politeness.DEFAULT, null, SupertextClient.TagHandling.NONE));
    }

    @Test
    @SuppressWarnings("unchecked")
    void webhookEventTypeConstants() throws Exception {
        Map<String, Object> s = spec("webhooks.json");
        Map<String, Object> constants = new LinkedHashMap<>();
        for (java.lang.reflect.Field f : WebhookEventTypes.class.getFields()) {
            constants.put(f.getName(), f.get(null));
        }
        assertEquals(((Map<String, Object>) s.get("testEventType")).get("WEBHOOK_TEST"), constants.remove("WEBHOOK_TEST"));
        assertEquals(s.get("eventTypes"), constants);
    }

    @Test
    void fusedFile() throws Exception {
        byte[] page = "<html><body><p data-st-id=\"1\">Hello</p></body></html>".getBytes(StandardCharsets.UTF_8);
        Map<String, String> htmlHeaders = new LinkedHashMap<>();
        htmlHeaders.put("Content-Type", "text/html");
        htmlHeaders.put("Content-Disposition", "attachment; filename*=UTF-8''seite-de.html");
        Fake fake = new Fake()
                .answer(202, "{\"translation_id\":\"ff-1\",\"briefing_applied\":false,\"service_label\":\"Verification\"}")
                .answer(200, "{\"status\":\"in_progress\",\"estimated_duration_left_in_seconds\":0}")
                .answer(200, "{\"status\":\"failed\",\"error\":\"The document held no text.\"}")
                .answer(202, "{\"status\":\"in_progress\"}")
                .answer(200, "<html><body><p data-st-id=\"1\">Hallo</p></body></html>", htmlHeaders)
                .answer(200, "{\"prices\":{\"chf\":40},\"estimated_duration_in_seconds\":14400,\"word_count\":120,\"character_count\":700,\"briefing_applied\":true,\"service_label\":\"Optimisation\"}");
        SupertextClient c = client(fake, "k");
        assertEquals(new FusedOrder("ff-1", false, "Verification", null), c.orderFusedFile(page, "page.html", "en", "de-CH", Politeness.MORE, null, false));
        assertEquals(BASE + "translate/fused/file", fake.requests.get(0).getUri().toString());
        for (String part : Arrays.asList("name=\"source_lang\"\r\n\r\nen", "name=\"target_lang\"\r\n\r\nde-CH", "name=\"politeness\"\r\n\r\nmore",
                "name=\"use_ocr\"\r\n\r\nfalse", "filename=\"page.html\"\r\nContent-Type: text/html")) {
            assertTrue(fake.body(0).contains(part), part);
        }
        assertFalse(fake.body(0).contains("name=\"briefing\""));
        assertEquals(new FusedStatus("in_progress", null, 0, null), c.getFusedFileStatus("ff-1"));
        assertEquals(BASE + "translate/fused/file/ff-1/status", fake.requests.get(1).getUri().toString());
        FusedStatus failed = c.getFusedFileStatus("ff-1");
        assertEquals(Arrays.asList("failed", "The document held no text."), Arrays.asList(failed.getStatus(), failed.getError()));
        assertNull(c.downloadFusedFile("ff-1"));
        DownloadedFile file = c.downloadFusedFile("ff-1");
        assertEquals(BASE + "translate/fused/file/ff-1/translation", fake.requests.get(4).getUri().toString());
        assertEquals("seite-de.html", file.getFileName());
        assertTrue(new String(file.getContent(), StandardCharsets.UTF_8).contains("Hallo"));
        FusedQuote q = c.quoteFusedFile(page, "page.html", "en", "de-CH", Politeness.DEFAULT, "Formal, for customers", null);
        assertEquals(Arrays.asList(40.0, 14400, 120, 700, true), Arrays.asList(q.getPrices().get("chf"), q.getEstimatedDurationSeconds(), q.getWordCount(), q.getCharacterCount(), q.isBriefingApplied()));
        assertEquals(BASE + "translate/fused/file/quote", fake.requests.get(5).getUri().toString());
        assertTrue(fake.body(5).contains("name=\"briefing\"\r\n\r\nFormal, for customers"));
        assertEquals("unsupported_language", codeOf(() -> {
            try {
                c.orderFusedFile(new byte[] {1}, "a.html", "", "de-CH", Politeness.DEFAULT, null, null);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }));
        assertEquals(6, fake.requests.size());
    }

    @Test
    void webhookCrud() throws Exception {
        String hook = "{\"id\":\"h1\",\"url\":\"https://cms.example/hook\",\"event_types\":[\"translation.ai_file.completed\"],\"description\":null,\"status\":\"active\","
                + "\"disabled_reason\":null,\"created_at\":\"2026\",\"last_delivery_at\":null,\"last_failure_at\":null,\"last_failure_reason\":null,\"consecutive_failures\":0";
        Fake fake = new Fake().answer(201, hook + ",\"secret\":\"whsec_abc\"}").answer(200, "{\"items\":[" + hook + "}]}").answer(200, hook + "}")
                .answer(204, "").answer(200, "{\"delivered\":true,\"status_code\":200,\"error\":null,\"duration_ms\":42}");
        SupertextClient c = client(fake, "k");
        Webhook created = c.createWebhook("https://cms.example/hook", Collections.singletonList("translation.ai_file.completed"), null);
        assertEquals("whsec_abc", created.getSecret());
        assertFalse(created.toString().contains("whsec_abc"));
        assertEquals("{\"url\":\"https://cms.example/hook\",\"event_types\":[\"translation.ai_file.completed\"]}", fake.body(0));
        assertEquals(1, c.listWebhooks().size());
        c.updateWebhook("h1", null, null, null, true, true);
        assertEquals("{\"description\":null,\"enabled\":true}", fake.body(2));
        assertEquals("PATCH", fake.requests.get(2).getMethod());
        c.deleteWebhook("h1");
        assertEquals(new WebhookTestResult(true, 200, null, 42), c.testWebhook("h1"));
    }

    @Test
    void nothingSentForBlankTargetOrKey() {
        Fake fake = new Fake();
        assertEquals("unsupported_language", codeOf(() -> {
            try {
                client(fake, "k").translateTexts(Collections.singletonMap("a", Segment.text("x")), " ");
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }));
        assertEquals("missing_api_key", codeOf(() -> {
            try {
                client(fake, " ").getAccount();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }));
        assertTrue(fake.requests.isEmpty());
    }

    @Test
    void fileNameFrom() {
        assertEquals("a b.docx", SupertextClient.fileNameFrom("attachment; filename=\"a b.docx\""));
        assertEquals("Zürich.docx", SupertextClient.fileNameFrom("attachment; filename=x.pdf; filename*=UTF-8''Z%C3%BCrich.docx"));
        assertNull(SupertextClient.fileNameFrom(null));
    }
}
