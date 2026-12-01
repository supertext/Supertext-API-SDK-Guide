using System.Net;
using System.Text;
using System.Text.Json;
using Supertext.Sdk.V1;
using V2 = Supertext.Sdk.V2;

namespace Supertext.Sdk.Tests;

/// <summary>API v2: the shared vectors in spec/v2/ and the client against a scripted handler.</summary>
public class V2Tests
{
    private const string Base = "https://api-platform.supertext.com/v1/";

    public static IEnumerable<object[]> AuthCases() => Spec.Cases("v2/auth-header.json", "cases");
    public static IEnumerable<object[]> ErrorCases() => Spec.Cases("v2/errors.json", "http");
    public static IEnumerable<object[]> StatusCases() => Spec.Cases("v2/errors.json", "fileStatus");
    public static IEnumerable<object[]> BatchingCases() => Spec.Cases("v2/batching.json", "cases", "name");
    public static IEnumerable<object[]> WebhookCases() => Spec.Cases("v2/webhooks.json", "cases", "name");
    public static IEnumerable<object[]> KeyCheckCases() => Spec.Cases("v2/api-key-check.json", "apiKeyCheck");

    private static JsonElement Case(string json) => JsonDocument.Parse(json).RootElement.Clone();

    private static string? NullableInt(JsonElement e, string name) => e.GetProperty(name).ValueKind == JsonValueKind.Null ? null : e.GetProperty(name).GetInt32().ToString(System.Globalization.CultureInfo.InvariantCulture);

    [Theory]
    [MemberData(nameof(AuthCases))]
    public void AuthHeader(string name, string json)
    {
        _ = name;
        var c = Case(json);
        var key = c.GetProperty("apiKey").GetString();
        if (c.Str("error") is { } error)
        {
            Assert.Equal(error, Assert.Throws<V2.SupertextException>(() => V2.SupertextClient.AuthHeader(key)).Code);
        }
        else
        {
            Assert.Equal(c.Str("header"), V2.SupertextClient.AuthHeader(key));
        }
    }

    [Theory]
    [MemberData(nameof(ErrorCases))]
    public void Errors(string name, string json)
    {
        _ = name;
        var c = Case(json);
        var e = V2.SupertextException.ForResponse(c.GetProperty("status").GetInt32(), c.GetProperty("body").GetString()!);
        Assert.Equal(c.Str("code"), e.Code);
        Assert.Equal(c.GetProperty("status").GetInt32(), e.Status);
        Assert.Equal(c.Str("apiErrorCode"), e.ApiErrorCode);
        Assert.Equal(c.Str("errorId"), e.ErrorId);
        Assert.Equal(c.Str("reason"), e.Reason);
        Assert.Equal(c.Str("detail"), e.Detail);
    }

    [Theory]
    [MemberData(nameof(StatusCases))]
    public void StatusValues(string name, string json)
    {
        _ = name;
        var c = Case(json);
        var e = V2.SupertextException.ForStatusValue(c.Str("kind")!, c.Str("status")!, c.Str("error"));
        Assert.Equal(c.Str("code"), e?.Code);
        Assert.Equal(c.Str("detail"), e?.Detail);
    }

    [Theory]
    [MemberData(nameof(BatchingCases))]
    public void Batching(string name, string json)
    {
        _ = name;
        var c = Case(json);
        var segments = c.GetProperty("segments").EnumerateArray()
            .Select(s => new KeyValuePair<string, Segment>(s.Str("key")!, new Segment(s.Str("text")!, s.GetProperty("html").GetBoolean()))).ToList();
        var plan = V2.SupertextClient.PlanRequests(segments, c.GetProperty("maxCharacters").GetInt32())
            .Select(r => new { kind = r.Kind, keys = r.Keys }).ToList();
        Assert.Equal(c.GetProperty("batches").GetRawText().Replace(" ", "", StringComparison.Ordinal).Replace("\n", "", StringComparison.Ordinal), JsonSerializer.Serialize(plan));
        Assert.Equal(V2.SupertextClient.DefaultMaxTextCharacters, Spec.Load("v2/batching.json").GetProperty("defaultMaxCharacters").GetInt32());
    }

    [Theory]
    [MemberData(nameof(WebhookCases))]
    public void Webhooks(string name, string json)
    {
        _ = name;
        var c = Case(json);
        var headers = c.GetProperty("headers").EnumerateObject().Select(p => new KeyValuePair<string, string>(p.Name, p.Value.GetString()!)).ToList();
        var now = DateTimeOffset.FromUnixTimeSeconds(c.GetProperty("now").GetInt64());
        if (c.Str("error") is { } error)
        {
            Assert.Equal(error, Assert.Throws<V2.SupertextException>(() => V2.Webhooks.Verify(c.Str("secret")!, headers, c.Str("body")!, now)).Code);
        }
        else
        {
            var e = V2.Webhooks.Verify(c.Str("secret")!, headers, c.Str("body")!, now);
            var expected = c.GetProperty("event");
            Assert.Equal(expected.Str("id"), e.Id);
            Assert.Equal(expected.Str("type"), e.Type);
            Assert.Equal(expected.Str("timestamp"), e.Timestamp);
            Assert.True(JsonElement.DeepEquals(expected.GetProperty("data"), e.Data));
        }
    }

    [Fact]
    public void Fingerprints()
    {
        foreach (var c in Spec.Load("v2/api-key-check.json").GetProperty("fingerprint").EnumerateArray())
        {
            Assert.Equal(c.Str("fingerprint"), V2.SupertextClient.FingerprintOf(c.Str("apiKey")));
        }
    }

    [Theory]
    [MemberData(nameof(KeyCheckCases))]
    public async Task KeyCheck(string name, string json)
    {
        _ = name;
        var c = Case(json);
        var answer = c.GetProperty("answer");
        var api = new Scripted(answer.TryGetProperty("transportError", out _)
            ? _ => throw new HttpRequestException("down")
            : _ => Answer(answer.GetProperty("status").GetInt32(), answer.Str("body")!));
        var check = await Client(api, "st_live_abc123").CheckApiKeyAsync();
        Assert.Equal(c.Str("status"), check.Status);
        Assert.Equal(NullableInt(c, "httpStatus"), check.HttpStatus?.ToString(System.Globalization.CultureInfo.InvariantCulture));
        Assert.Equal(c.Str("errorCode"), check.ErrorCode);
        Assert.Equal(V2.SupertextClient.FingerprintOf("st_live_abc123"), check.Fingerprint);
        Assert.Equal(["GET account"], api.Calls());
    }

    private sealed record Call(HttpMethod Method, string Url, Dictionary<string, string> Headers, string Body);

    private sealed class Scripted(params Func<Call, HttpResponseMessage>[] answers) : HttpMessageHandler
    {
        private readonly Queue<Func<Call, HttpResponseMessage>> queue = new(answers);

        public List<Call> Requests { get; } = [];

        public List<string> Calls() => Requests.Select(r => $"{r.Method} {r.Url[Base.Length..]}").ToList();

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var headers = request.Headers.ToDictionary(h => h.Key, h => string.Join(",", h.Value), StringComparer.OrdinalIgnoreCase);
            var body = request.Content is null ? string.Empty : Encoding.UTF8.GetString(await request.Content.ReadAsByteArrayAsync(cancellationToken));
            if (request.Content is not null)
            {
                headers["Content-Type"] = request.Content.Headers.NonValidated.TryGetValues("Content-Type", out var ct) ? ct.First() : string.Empty;
            }
            var call = new Call(request.Method, request.RequestUri!.ToString(), headers, body);
            Requests.Add(call);
            return queue.Dequeue()(call);
        }
    }

    private static HttpResponseMessage Answer(int status, string body, string? retryAfter = null, string? disposition = null)
    {
        var response = new HttpResponseMessage((HttpStatusCode)status) { Content = new StringContent(body, Encoding.UTF8, "application/json") };
        if (retryAfter is not null)
        {
            response.Headers.TryAddWithoutValidation("Retry-After", retryAfter);
        }
        if (disposition is not null)
        {
            response.Content.Headers.TryAddWithoutValidation("Content-Disposition", disposition);
        }
        return response;
    }

    private static Func<Call, HttpResponseMessage> Js(string body, int status = 200, string? retryAfter = null) => _ => Answer(status, body, retryAfter);

    private static V2.SupertextClient Client(Scripted api, string key = "k", FakeTime? time = null) =>
        new(key, new V2.SupertextClientOptions { HttpClient = new HttpClient(api), Sleep = (time ?? new FakeTime()).Sleep, TimeProvider = time ?? new FakeTime() });

    private static JsonElement Body(Call call) => JsonDocument.Parse(call.Body).RootElement.Clone();

    [Fact]
    public async Task TranslateText()
    {
        var api = new Scripted(Js("""{"request_id":"r1","detected_source_lang":"en","translated_text":["Hallo"],"enforced_terms":{"shop":"Laden"}}"""));
        var r = await Client(api, " Bearer st_live_k ").TranslateTextAsync(["Hello"], "de-CH", "en", Politeness.More, new Dictionary<string, string> { ["shop"] = "Laden" }, V2.TagHandling.Html);
        Assert.Equal(["Hallo"], r.Translations);
        Assert.Equal(("en", "r1", "Laden"), (r.DetectedSourceLang, r.RequestId, r.EnforcedTerms!["shop"]));
        Assert.Equal("Bearer st_live_k", api.Requests[0].Headers["Authorization"]);
        Assert.Equal("application/json", api.Requests[0].Headers["Content-Type"]);
        Assert.Equal("""{"text":["Hello"],"target_lang":"de-CH","source_lang":"en","politeness":"more","glossary":{"shop":"Laden"},"tag_handling":"html"}""", api.Requests[0].Body);

        var wrong = new Scripted(Js("""{"translated_text":["x"]}"""));
        Assert.Equal("incomplete_response", (await Assert.ThrowsAsync<V2.SupertextException>(() => Client(wrong).TranslateTextAsync(["a", "b"], "de-CH"))).Code);
    }

    [Fact]
    public async Task RetriesThenProblemAndNeverLeaksTheKey()
    {
        var time = new FakeTime();
        var api = new Scripted(Js("""{"code":"rate_limited"}""", 429, "2"), Js("""{"code":"payment_required","detail":"Top up.","error_id":"e1","reason":"insufficient_credit"}""", 402));
        var e = await Assert.ThrowsAsync<V2.SupertextException>(() => Client(api, time: time).TranslateTextAsync(["a"], "de-CH"));
        Assert.Equal(("insufficient_credit", "insufficient_credit", "e1", "Top up."), (e.Code, e.Reason, e.ErrorId, e.Detail));
        Assert.Equal([TimeSpan.FromSeconds(2)], time.Sleeps);

        var leak = new Scripted(_ => new HttpResponseMessage(HttpStatusCode.Unauthorized) { Content = new StringContent("bad key st_live_secret123") });
        var e2 = await Assert.ThrowsAsync<V2.SupertextException>(() => Client(leak, "st_live_secret123").GetAccountAsync());
        Assert.DoesNotContain("st_live_secret123", e2.Message, StringComparison.Ordinal);
        Assert.Equal("bad key ***", e2.Detail);
    }

    [Fact]
    public async Task TranslateTextsUsesTextHtmlAndFile()
    {
        var api = new Scripted(
            c => Answer(200, JsonSerializer.Serialize(new { translated_text = Body(c).GetProperty("text").EnumerateArray().Select(t => "T:" + t.GetString()) })),
            c => Answer(200, JsonSerializer.Serialize(new { translated_text = Body(c).GetProperty("text").EnumerateArray().Select(t => "H:" + t.GetString()) })),
            Js("""{"file_id":"f1"}""", 202),
            Js("""{"status":"done"}"""),
            _ => Answer(200, "<div data-st-id=\"0\">LONG</div>\n", disposition: "attachment; filename=\"c.html\""),
            Js("""{"status":"deleted"}"""));
        var segments = new List<KeyValuePair<string, Segment>> { new("a", "one"), new("b", new Segment("<b>two</b>", true)), new("c", " "), new("d", "long text here") };
        var result = await Client(api).TranslateTextsAsync(segments, "de-CH", maxCharacters: 10);
        Assert.Equal(["a", "b", "c", "d"], result.Keys);
        Assert.Equal(["T:one", "H:<b>two</b>", " ", "LONG"], result.Values);
        Assert.Equal(["POST translate/ai/text", "POST translate/ai/text", "POST translate/ai/file", "GET translate/ai/file/f1/status", "GET translate/ai/file/f1/translation", "DELETE translate/ai/file/f1"], api.Calls());
        Assert.False(Body(api.Requests[0]).TryGetProperty("tag_handling", out _));
        Assert.Equal("html", Body(api.Requests[1]).GetProperty("tag_handling").GetString());
        Assert.Contains("Content-Type: text/html\r\n", api.Requests[2].Body, StringComparison.Ordinal);
    }

    [Fact]
    public async Task FailedFileDeletes()
    {
        var api = new Scripted(Js("""{"file_id":"f1"}""", 202), Js("""{"status":"translating"}"""), Js("""{"status":"error","error":"Corrupt."}"""), Js("{}"));
        var e = await Assert.ThrowsAsync<V2.SupertextException>(() => Client(api).TranslateFileAsync([1, 2], "a.docx", "fr-CH", glossary: new Dictionary<string, string> { ["a"] = "b" }, useOcr: false));
        Assert.Equal(("translation_error", "Corrupt."), (e.Code, e.Detail));
        Assert.Equal(HttpMethod.Delete, api.Requests[^1].Method);
        Assert.Contains("wordprocessingml.document", api.Requests[0].Body, StringComparison.Ordinal);
        Assert.Contains("name=\"glossary\"\r\n\r\n{\"a\":\"b\"}", api.Requests[0].Body, StringComparison.Ordinal);
        Assert.Contains("name=\"use_ocr\"\r\n\r\nfalse", api.Requests[0].Body, StringComparison.Ordinal);
    }

    [Fact]
    public async Task NotReadyFusedFeaturesDetectionQuotes()
    {
        var api = new Scripted(
            Js("""{"status":"in_progress"}""", 202),
            Js("""{"status":"in_progress"}""", 202),
            Js("""{"translated_text":"Geprüft"}"""),
            Js("""{"translation_id":"u-1","briefing_applied":true,"service_label":"Optimisation","request_id":"r"}""", 202),
            Js("""{"supported_features":[{"source_lang":"en","target_lang":"de-CH","features":["supports_politeness"]},{"bad":1}]}"""),
            Js("""{"detected_languages":[{"lang_code":"en","confidence":0.9,"supports_translation":true}]}"""),
            Js("""{"character_count":5,"prices":{"chf":0.0001,"bad":"x"}}"""));
        var c = Client(api);
        Assert.Null(await c.DownloadFileAsync("x"));
        Assert.Null(await c.GetFusedTextAsync("t"));
        Assert.Equal("Geprüft", await c.GetFusedTextAsync("t"));
        var order = await c.OrderFusedTextAsync("Hello", "en", "de-CH", briefing: "Friendly", idempotencyKey: "idem-1");
        Assert.Equal(new V2.FusedOrder("u-1", true, "Optimisation", "r"), order);
        Assert.Equal("idem-1", api.Requests[3].Headers["Idempotency-Key"]);
        Assert.Equal("""{"text":"Hello","source_lang":"en","target_lang":"de-CH","briefing":"Friendly"}""", api.Requests[3].Body);
        var features = await c.GetFeaturesAsync("en", "de-CH");
        Assert.Equal(("en", "de-CH", "supports_politeness"), (features.Single().SourceLang, features.Single().TargetLang, features.Single().Features.Single()));
        Assert.Equal(Base + "features?source_lang=en&target_lang=de-CH", api.Requests[4].Url);
        Assert.Equal([new V2.DetectedLanguage("en", 0.9, true)], await c.DetectLanguageAsync("Hello"));
        var q = await c.QuoteTextAsync(["Hello"], "de-CH");
        Assert.Equal((5, 0.0001, 1), (q.CharacterCount, q.Prices["chf"], q.Prices.Count));
    }

    [Fact]
    public void WebhookEventTypeConstants()
    {
        var spec = Spec.Load("v2/webhooks.json");
        static string Snake(string name) => string.Concat(name.Select((ch, i) => i > 0 && char.IsUpper(ch) ? "_" + ch : char.ToUpperInvariant(ch).ToString()));
        var constants = typeof(V2.WebhookEventTypes).GetFields().ToDictionary(f => Snake(f.Name), f => (string)f.GetRawConstantValue()!);
        Assert.Equal(spec.GetProperty("testEventType").GetProperty("WEBHOOK_TEST").GetString(), constants["WEBHOOK_TEST"]);
        constants.Remove("WEBHOOK_TEST");
        var expected = spec.GetProperty("eventTypes").EnumerateObject().ToDictionary(p => p.Name, p => p.Value.GetString()!);
        Assert.Equal(expected.OrderBy(p => p.Key), constants.OrderBy(p => p.Key));
    }

    [Fact]
    public async Task FusedFile()
    {
        var page = Encoding.UTF8.GetBytes("<html><body><p data-st-id=\"1\">Hello</p></body></html>");
        var api = new Scripted(
            Js("""{"translation_id":"ff-1","briefing_applied":false,"service_label":"Verification"}""", 202),
            Js("""{"status":"in_progress","estimated_duration_left_in_seconds":0}"""),
            Js("""{"status":"failed","error":"The document held no text."}"""),
            Js("""{"status":"in_progress"}""", 202),
            _ =>
            {
                var r = new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent("<html><body><p data-st-id=\"1\">Hallo</p></body></html>", Encoding.UTF8, "text/html") };
                r.Content.Headers.TryAddWithoutValidation("Content-Disposition", "attachment; filename*=UTF-8''seite-de.html");
                return r;
            },
            Js("""{"prices":{"chf":40},"estimated_duration_in_seconds":14400,"word_count":120,"character_count":700,"briefing_applied":true,"service_label":"Optimisation"}"""));
        var c = Client(api);
        Assert.Equal(new V2.FusedOrder("ff-1", false, "Verification", null), await c.OrderFusedFileAsync(page, "page.html", "en", "de-CH", Politeness.More, useOcr: false));
        Assert.Equal(Base + "translate/fused/file", api.Requests[0].Url);
        foreach (var part in new[] { "name=\"source_lang\"\r\n\r\nen", "name=\"target_lang\"\r\n\r\nde-CH", "name=\"politeness\"\r\n\r\nmore", "name=\"use_ocr\"\r\n\r\nfalse", "filename=\"page.html\"\r\nContent-Type: text/html" })
        {
            Assert.Contains(part, api.Requests[0].Body, StringComparison.Ordinal);
        }
        Assert.DoesNotContain("name=\"briefing\"", api.Requests[0].Body, StringComparison.Ordinal);
        Assert.Equal(new V2.FusedStatus("in_progress", null, 0, null), await c.GetFusedFileStatusAsync("ff-1"));
        Assert.Equal(Base + "translate/fused/file/ff-1/status", api.Requests[1].Url);
        var failed = await c.GetFusedFileStatusAsync("ff-1");
        Assert.Equal(("failed", "The document held no text."), (failed.Status, failed.Error));
        Assert.Null(await c.DownloadFusedFileAsync("ff-1"));
        var file = await c.DownloadFusedFileAsync("ff-1");
        Assert.Equal(Base + "translate/fused/file/ff-1/translation", api.Requests[4].Url);
        Assert.NotNull(file);
        Assert.Equal("seite-de.html", file.FileName);
        Assert.Contains("Hallo", Encoding.UTF8.GetString(file.Content), StringComparison.Ordinal);
        var q = await c.QuoteFusedFileAsync(page, "page.html", "en", "de-CH", briefing: "Formal, for customers");
        Assert.Equal((40.0, 14400, 120, 700, true), (q.Prices["chf"], q.EstimatedDurationSeconds, q.WordCount, q.CharacterCount, q.BriefingApplied));
        Assert.Equal(Base + "translate/fused/file/quote", api.Requests[5].Url);
        Assert.Contains("name=\"briefing\"\r\n\r\nFormal, for customers", api.Requests[5].Body, StringComparison.Ordinal);
        Assert.Equal("unsupported_language", (await Assert.ThrowsAsync<V2.SupertextException>(() => c.OrderFusedFileAsync([1], "a.html", "", "de-CH"))).Code);
        Assert.Equal(6, api.Requests.Count);
    }

    [Fact]
    public async Task WebhookCrud()
    {
        const string hook = """{"id":"h1","url":"https://cms.example/hook","event_types":["translation.ai_file.completed"],"description":null,"status":"active","disabled_reason":null,"created_at":"2026","last_delivery_at":null,"last_failure_at":null,"last_failure_reason":null,"consecutive_failures":0""";
        var api = new Scripted(Js(hook + ""","secret":"whsec_abc"}""", 201), Js("""{"items":[""" + hook + "}]}"), Js(hook + "}"), _ => new HttpResponseMessage(HttpStatusCode.NoContent), Js("""{"delivered":true,"status_code":200,"error":null,"duration_ms":42}"""));
        var c = Client(api);
        var created = await c.CreateWebhookAsync("https://cms.example/hook", ["translation.ai_file.completed"]);
        Assert.Equal("whsec_abc", created.Secret);
        Assert.DoesNotContain("whsec_abc", created.ToString(), StringComparison.Ordinal);
        Assert.Equal("""{"url":"https://cms.example/hook","event_types":["translation.ai_file.completed"]}""", api.Requests[0].Body);
        Assert.Single(await c.ListWebhooksAsync());
        await c.UpdateWebhookAsync("h1", enabled: true, clearDescription: true);
        Assert.Equal("""{"description":null,"enabled":true}""", api.Requests[2].Body);
        Assert.Equal(HttpMethod.Patch, api.Requests[2].Method);
        await c.DeleteWebhookAsync("h1");
        Assert.Equal(new V2.WebhookTestResult(true, 200, null, 42), await c.TestWebhookAsync("h1"));
    }

    [Fact]
    public async Task NothingSentForBlankTargetOrKey()
    {
        var api = new Scripted();
        Assert.Equal("unsupported_language", (await Assert.ThrowsAsync<V2.SupertextException>(() => Client(api).TranslateTextsAsync([new("a", "x")], " "))).Code);
        Assert.Equal("missing_api_key", (await Assert.ThrowsAsync<V2.SupertextException>(() => Client(api, " ").GetAccountAsync())).Code);
        Assert.Empty(api.Requests);
    }

    [Fact]
    public void FileNameFrom()
    {
        Assert.Equal("a b.docx", V2.SupertextClient.FileNameFrom("attachment; filename=\"a b.docx\""));
        Assert.Equal("Zürich.docx", V2.SupertextClient.FileNameFrom("attachment; filename=x.pdf; filename*=UTF-8''Z%C3%BCrich.docx"));
        Assert.Null(V2.SupertextClient.FileNameFrom(null));
    }
}
