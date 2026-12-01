package com.supertext.sdk.v2

import com.supertext.sdk.HttpResponseData
import com.supertext.sdk.v1.FakeTransport
import com.supertext.sdk.v1.Politeness
import com.supertext.sdk.v1.RecordingSleeper
import com.supertext.sdk.v1.Segment
import com.supertext.sdk.v1.Spec
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** API v2: the shared vectors in spec/v2/ and the client against a scripted transport. */
class V2Test {
    private val base = "https://api-platform.supertext.com/v1/"

    private fun spec(name: String) = Spec.load("v2/$name")

    private fun int(v: Any?): Int? = (v as Number?)?.toInt()

    private fun codeOf(run: () -> Unit): String = assertThrows<SupertextException> { run() }.code.value

    private fun client(fake: FakeTransport, key: String) =
        SupertextClient(key, transport = fake, sleeper = RecordingSleeper(), wallClock = Clock.fixed(Instant.parse("2026-11-01T00:00:00Z"), ZoneOffset.UTC))

    private fun FakeTransport.calls() = requests.map { "${it.method} ${it.uri.toString().removePrefix(base)}" }

    private fun FakeTransport.body(i: Int) = FakeTransport.body(requests[i])!!

    @TestFactory
    fun authHeader(): List<DynamicTest> = Spec.list(spec("auth-header.json"), "cases").map { c ->
        DynamicTest.dynamicTest("key \"${c["apiKey"]}\"") {
            val key = c["apiKey"] as String?
            if (c.containsKey("error")) {
                assertEquals(c["error"], codeOf { SupertextClient.authHeader(key) })
            } else {
                assertEquals(c["header"], SupertextClient.authHeader(key))
            }
        }
    }

    @TestFactory
    fun errors(): List<DynamicTest> = Spec.list(spec("errors.json"), "http").map { c ->
        DynamicTest.dynamicTest("${c["status"]} ${c["code"]}") {
            val e = SupertextException.forResponse(int(c["status"])!!, c["body"] as String)
            assertEquals(c["code"], e.code.value)
            assertEquals(int(c["status"]), e.status)
            assertEquals(c["apiErrorCode"], e.apiErrorCode)
            assertEquals(c["errorId"], e.errorId)
            assertEquals(c["reason"], e.reason)
            assertEquals(c["detail"], e.detail)
        }
    }

    @TestFactory
    fun statusValues(): List<DynamicTest> = Spec.list(spec("errors.json"), "fileStatus").map { c ->
        DynamicTest.dynamicTest("${c["kind"]} ${c["status"]}") {
            val e = SupertextException.forStatusValue(c["kind"] as String, c["status"] as String, c["error"] as String?)
            assertEquals(c["code"], e?.code?.value)
            assertEquals(c["detail"], e?.detail)
        }
    }

    @TestFactory
    fun batching(): List<DynamicTest> {
        val s = spec("batching.json")
        assertEquals(SupertextClient.DEFAULT_MAX_TEXT_CHARACTERS, int(s["defaultMaxCharacters"]))
        return Spec.list(s, "cases").map { c ->
            DynamicTest.dynamicTest(c["name"] as String) {
                val segments = LinkedHashMap<String, Segment>()
                for (seg in Spec.list(c, "segments")) segments[seg["key"] as String] = Segment(seg["text"] as String, seg["html"] == true)
                val plan = SupertextClient.planRequests(segments, int(c["maxCharacters"])!!).map { mapOf("kind" to it.kind, "keys" to it.keys) }
                assertEquals(c["batches"], plan)
            }
        }
    }

    @TestFactory
    fun webhooks(): List<DynamicTest> = Spec.list(spec("webhooks.json"), "cases").map { c ->
        DynamicTest.dynamicTest(c["name"] as String) {
            val headers = Spec.strings(c["headers"])!!
            val now = Instant.ofEpochSecond((c["now"] as Number).toLong())
            if (c.containsKey("error")) {
                assertEquals(c["error"], codeOf { Webhooks.verify(c["secret"] as String?, headers, c["body"] as String, now) })
            } else {
                val e = Webhooks.verify(c["secret"] as String?, headers, c["body"] as String, now)
                assertEquals(c["event"], mapOf("id" to e.id, "type" to e.type, "timestamp" to e.timestamp, "data" to e.data))
            }
        }
    }

    @TestFactory
    fun keyCheck(): List<DynamicTest> {
        val s = spec("api-key-check.json")
        for (c in Spec.list(s, "fingerprint")) assertEquals(c["fingerprint"], SupertextClient.fingerprint(c["apiKey"] as String?))
        return Spec.list(s, "apiKeyCheck").map { c ->
            DynamicTest.dynamicTest(c["status"].toString()) {
                val answer = Spec.obj(c["answer"])
                val fake = FakeTransport()
                if (answer.containsKey("transportError")) fake.fail(IOException("down")) else fake.answer(int(answer["status"])!!, answer["body"] as String?)
                val check = client(fake, "st_live_abc123").checkApiKey()
                assertEquals(c["status"], check.status.value)
                assertEquals(int(c["httpStatus"]), check.httpStatus)
                assertEquals(c["errorCode"], check.errorCode)
                assertEquals(SupertextClient.fingerprint("st_live_abc123"), check.fingerprint)
                assertEquals(listOf("GET account"), fake.calls())
            }
        }
    }

    @Test
    fun translateText() {
        val fake = FakeTransport().answer(200, """{"request_id":"r1","detected_source_lang":"en","translated_text":["Hallo"],"enforced_terms":{"shop":"Laden"}}""")
        val r = client(fake, " Bearer st_live_k ").translateText(listOf("Hello"), "de-CH", "en", Politeness.MORE, mapOf("shop" to "Laden"), TagHandling.HTML)
        assertEquals(TextTranslation(listOf("Hallo"), "en", mapOf("shop" to "Laden"), "r1"), r)
        assertEquals("Bearer st_live_k", fake.requests[0].headers["Authorization"])
        assertEquals("application/json", fake.requests[0].headers["Content-Type"])
        assertEquals("""{"text":["Hello"],"target_lang":"de-CH","source_lang":"en","politeness":"more","glossary":{"shop":"Laden"},"tag_handling":"html"}""", fake.body(0))
        val wrong = FakeTransport().answer(200, """{"translated_text":["x"]}""")
        assertEquals("incomplete_response", codeOf { client(wrong, "k").translateText(listOf("a", "b"), "de-CH") })
    }

    @Test
    fun retriesThenProblemAndNeverLeaksTheKey() {
        val sleeper = RecordingSleeper()
        val fake = FakeTransport().answer(429, """{"code":"rate_limited"}""", mapOf("Retry-After" to "2"))
            .answer(402, """{"code":"payment_required","detail":"Top up.","error_id":"e1","reason":"insufficient_credit"}""")
        val e = assertThrows<SupertextException> { SupertextClient("k", transport = fake, sleeper = sleeper).translateText(listOf("a"), "de-CH") }
        assertEquals(listOf("insufficient_credit", "insufficient_credit", "e1", "Top up."), listOf(e.code.value, e.reason, e.errorId, e.detail))
        assertEquals(listOf(2000L), sleeper.slept)

        val leak = FakeTransport().answer(401, "bad key st_live_secret123")
        val e2 = assertThrows<SupertextException> { client(leak, "st_live_secret123").getAccount() }
        assertFalse(e2.message!!.contains("st_live_secret123"))
        assertEquals("bad key ***", e2.detail)
        assertFalse(client(leak, "st_live_secret123").toString().contains("st_live_secret123"))
    }

    @Test
    fun translateTextsUsesTextHtmlAndFile() {
        val fake = FakeTransport()
            .answer(200, """{"translated_text":["T:one"]}""")
            .answer(200, """{"translated_text":["H:<b>two</b>"]}""")
            .answer(202, """{"file_id":"f1"}""")
            .answer(200, """{"status":"done"}""")
            .answer(200, "<div data-st-id=\"0\">LONG</div>\n", mapOf("Content-Disposition" to "attachment; filename=\"c.html\""))
            .answer(200, """{"status":"deleted"}""")
        val segments = linkedMapOf("a" to Segment.text("one"), "b" to Segment.html("<b>two</b>"), "c" to Segment.text(" "), "d" to Segment.text("long text here"))
        val out = client(fake, "k").translateTexts(segments, "de-CH", maxCharacters = 10)
        assertEquals(listOf("a", "b", "c", "d"), out.keys.toList())
        assertEquals(listOf("T:one", "H:<b>two</b>", " ", "LONG"), out.values.toList())
        assertEquals(
            listOf("POST translate/ai/text", "POST translate/ai/text", "POST translate/ai/file", "GET translate/ai/file/f1/status",
                "GET translate/ai/file/f1/translation", "DELETE translate/ai/file/f1"),
            fake.calls(),
        )
        assertFalse(fake.body(0).contains("tag_handling"))
        assertTrue(fake.body(1).contains("\"tag_handling\":\"html\""))
        assertTrue(fake.body(2).contains("Content-Type: text/html\r\n"))
    }

    @Test
    fun failedFileDeletesAndBinaryDownloads() {
        val fake = FakeTransport().answer(202, """{"file_id":"f1"}""").answer(200, """{"status":"translating"}""")
            .answer(200, """{"status":"error","error":"Corrupt."}""").answer(200, "{}")
        val e = assertThrows<SupertextException> {
            client(fake, "k").translateFile(byteArrayOf(1, 2), "a.docx", "fr-CH", glossary = mapOf("a" to "b"), useOcr = false)
        }
        assertEquals(listOf("translation_error", "Corrupt."), listOf(e.code.value, e.detail))
        assertEquals("DELETE", fake.requests[3].method)
        assertTrue(fake.body(0).contains("wordprocessingml.document"))
        assertTrue(fake.body(0).contains("name=\"glossary\"\r\n\r\n{\"a\":\"b\"}"))
        assertTrue(fake.body(0).contains("name=\"use_ocr\"\r\n\r\nfalse"))

        val docx = byteArrayOf(80, 75, 3, 4, 0xff.toByte(), 0xfe.toByte(), 0)
        val binary = FakeTransport().handler { HttpResponseData.ofBytes(200, mapOf("Content-Disposition" to "attachment; filename=\"a.fr-CH.docx\""), docx) }
        val file = client(binary, "k").downloadFile("f1")!!
        assertArrayEquals(docx, file.content)
        assertEquals("a.fr-CH.docx", file.fileName)
    }

    @Test
    fun notReadyFusedFeaturesDetectionQuotes() {
        val fake = FakeTransport()
            .answer(202, """{"status":"in_progress"}""")
            .answer(202, """{"status":"in_progress"}""")
            .answer(200, """{"translated_text":"Geprüft"}""")
            .answer(202, """{"translation_id":"u-1","briefing_applied":true,"service_label":"Optimisation","request_id":"r"}""")
            .answer(200, """{"supported_features":[{"source_lang":"en","target_lang":"de-CH","features":["supports_politeness"]},{"bad":1}]}""")
            .answer(200, """{"detected_languages":[{"lang_code":"en","confidence":0.9,"supports_translation":true}]}""")
            .answer(200, """{"character_count":5,"prices":{"chf":0.0001,"bad":"x"}}""")
        val c = client(fake, "k")
        assertNull(c.downloadFile("x"))
        assertNull(c.getFusedText("t"))
        assertEquals("Geprüft", c.getFusedText("t"))
        assertEquals(FusedOrder("u-1", true, "Optimisation", "r"), c.orderFusedText("Hello", "en", "de-CH", briefing = "Friendly", idempotencyKey = "idem-1"))
        assertEquals("idem-1", fake.requests[3].headers["Idempotency-Key"])
        assertEquals("""{"text":"Hello","source_lang":"en","target_lang":"de-CH","briefing":"Friendly"}""", fake.body(3))
        assertEquals(listOf(FeatureSupport("en", "de-CH", listOf("supports_politeness"))), c.getFeatures("en", "de-CH"))
        assertEquals(base + "features?source_lang=en&target_lang=de-CH", fake.requests[4].uri.toString())
        assertEquals(listOf(DetectedLanguage("en", 0.9, true)), c.detectLanguage("Hello"))
        assertEquals(Quote(5, mapOf("chf" to 0.0001)), c.quoteText(listOf("Hello"), "de-CH"))
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun webhookEventTypeConstants() {
        val s = spec("webhooks.json")
        val constants = WebhookEventTypes::class.java.declaredFields
            .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .associate { it.name to it.get(null) as String }
            .toMutableMap()
        assertEquals((s["testEventType"] as Map<String, Any?>)["WEBHOOK_TEST"], constants.remove("WEBHOOK_TEST"))
        assertEquals(s["eventTypes"], constants)
    }

    @Test
    fun fusedFile() {
        val page = "<html><body><p data-st-id=\"1\">Hello</p></body></html>".toByteArray()
        val fake = FakeTransport()
            .answer(202, """{"translation_id":"ff-1","briefing_applied":false,"service_label":"Verification"}""")
            .answer(200, """{"status":"in_progress","estimated_duration_left_in_seconds":0}""")
            .answer(200, """{"status":"failed","error":"The document held no text."}""")
            .answer(202, """{"status":"in_progress"}""")
            .answer(
                200,
                "<html><body><p data-st-id=\"1\">Hallo</p></body></html>",
                mapOf("Content-Type" to "text/html", "Content-Disposition" to "attachment; filename*=UTF-8''seite-de.html"),
            )
            .answer(200, """{"prices":{"chf":40},"estimated_duration_in_seconds":14400,"word_count":120,"character_count":700,"briefing_applied":true,"service_label":"Optimisation"}""")
        val c = client(fake, "k")
        assertEquals(FusedOrder("ff-1", false, "Verification", null), c.orderFusedFile(page, "page.html", "en", "de-CH", Politeness.MORE, useOcr = false))
        assertEquals(base + "translate/fused/file", fake.requests[0].uri.toString())
        for (part in listOf("name=\"source_lang\"\r\n\r\nen", "name=\"target_lang\"\r\n\r\nde-CH", "name=\"politeness\"\r\n\r\nmore", "name=\"use_ocr\"\r\n\r\nfalse", "filename=\"page.html\"\r\nContent-Type: text/html")) {
            assertTrue(fake.body(0).contains(part), part)
        }
        assertFalse(fake.body(0).contains("name=\"briefing\""))
        assertEquals(FusedStatus("in_progress", null, 0, null), c.getFusedFileStatus("ff-1"))
        assertEquals(base + "translate/fused/file/ff-1/status", fake.requests[1].uri.toString())
        val failed = c.getFusedFileStatus("ff-1")
        assertEquals(listOf("failed", "The document held no text."), listOf(failed.status, failed.error))
        assertNull(c.downloadFusedFile("ff-1"))
        val file = c.downloadFusedFile("ff-1")!!
        assertEquals(base + "translate/fused/file/ff-1/translation", fake.requests[4].uri.toString())
        assertEquals("seite-de.html", file.fileName)
        assertTrue(String(file.content).contains("Hallo"))
        val q = c.quoteFusedFile(page, "page.html", "en", "de-CH", briefing = "Formal, for customers")
        assertEquals(listOf(40.0, 14400, 120, 700, true), listOf(q.prices["chf"], q.estimatedDurationSeconds, q.wordCount, q.characterCount, q.briefingApplied))
        assertEquals(base + "translate/fused/file/quote", fake.requests[5].uri.toString())
        assertTrue(fake.body(5).contains("name=\"briefing\"\r\n\r\nFormal, for customers"))
        assertEquals("unsupported_language", codeOf { c.orderFusedFile(byteArrayOf(1), "a.html", "", "de-CH") })
        assertEquals(6, fake.requests.size)
    }

    @Test
    fun webhookCrud() {
        val hook = """{"id":"h1","url":"https://cms.example/hook","event_types":["translation.ai_file.completed"],"description":null,"status":"active",""" +
            """"disabled_reason":null,"created_at":"2026","last_delivery_at":null,"last_failure_at":null,"last_failure_reason":null,"consecutive_failures":0"""
        val fake = FakeTransport().answer(201, "$hook,\"secret\":\"whsec_abc\"}").answer(200, "{\"items\":[$hook}]}").answer(200, "$hook}")
            .answer(204, "").answer(200, """{"delivered":true,"status_code":200,"error":null,"duration_ms":42}""")
        val c = client(fake, "k")
        val created = c.createWebhook("https://cms.example/hook", listOf("translation.ai_file.completed"))
        assertEquals("whsec_abc", created.secret)
        assertFalse(created.toString().contains("whsec_abc"))
        assertEquals("""{"url":"https://cms.example/hook","event_types":["translation.ai_file.completed"]}""", fake.body(0))
        assertEquals(1, c.listWebhooks().size)
        c.updateWebhook("h1", enabled = true, clearDescription = true)
        assertEquals("""{"description":null,"enabled":true}""", fake.body(2))
        assertEquals("PATCH", fake.requests[2].method)
        c.deleteWebhook("h1")
        assertEquals(WebhookTestResult(true, 200, null, 42), c.testWebhook("h1"))
    }

    @Test
    fun nothingSentForBlankTargetOrKey() {
        val fake = FakeTransport()
        assertEquals("unsupported_language", codeOf { client(fake, "k").translateTexts(mapOf("a" to Segment.text("x")), " ") })
        assertEquals("missing_api_key", codeOf { client(fake, " ").getAccount() })
        assertTrue(fake.requests.isEmpty())
    }

    @Test
    fun fileNameFrom() {
        assertEquals("a b.docx", SupertextClient.fileNameFrom("attachment; filename=\"a b.docx\""))
        assertEquals("Zürich.docx", SupertextClient.fileNameFrom("attachment; filename=x.pdf; filename*=UTF-8''Z%C3%BCrich.docx"))
        assertNull(SupertextClient.fileNameFrom(null))
    }
}
