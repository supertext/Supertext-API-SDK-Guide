using System.Globalization;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using Supertext.Sdk.V1;
using V1Client = Supertext.Sdk.V1.SupertextClient;

namespace Supertext.Sdk.V2;

/// <summary>
/// Client for the Supertext API v2 (https://api-platform.supertext.com/v1, workspace keys sent as
/// <c>Bearer st_live_…</c>): text translation in one request, AI file translation, language detection,
/// human review ("fused"), quotes, the account and webhooks. Thread-safe; reuse one instance per key.
/// </summary>
public sealed partial class SupertextClient
{
    /// <summary>The live API.</summary>
    public const string LiveBaseUrl = "https://api-platform.supertext.com/v1/";

    /// <summary>Characters per <c>POST translate/ai/text</c>: the API's limit.</summary>
    public const int DefaultMaxTextCharacters = 10_000;

    private const string SdkUserAgent = "supertext-sdk-dotnet";

    private readonly string apiKey;
    private readonly Uri baseUri;
    private readonly HttpClient http;
    private readonly SupertextClientOptions options;
    private readonly Func<TimeSpan, CancellationToken, Task> sleep;
    private readonly TimeProvider clock;
    private readonly string userAgent;

    /// <summary>Creates a client. A blank key doesn't throw here: the first request throws <c>missing_api_key</c>.</summary>
    public SupertextClient(string? apiKey, SupertextClientOptions? options = null)
    {
        this.apiKey = apiKey ?? string.Empty;
        this.options = options ?? new SupertextClientOptions();
        var baseUrl = this.options.BaseUrl;
        baseUri = new Uri(baseUrl.EndsWith('/') ? baseUrl : baseUrl + "/", UriKind.Absolute);
        http = this.options.HttpClient ?? V1Client.SharedHttpClient.Value;
        sleep = this.options.Sleep ?? Task.Delay;
        clock = this.options.TimeProvider ?? TimeProvider.System;
        userAgent = string.IsNullOrWhiteSpace(this.options.UserAgent) ? SdkUserAgent : SdkUserAgent + " " + this.options.UserAgent.Trim();
    }

    /// <summary><c>Bearer &lt;key&gt;</c> for a key as pasted (spec/v2/auth-header.json).</summary>
    /// <exception cref="SupertextException"><c>missing_api_key</c> for a blank key.</exception>
    public static string AuthHeader(string? apiKey)
    {
        var key = BearerPrefix().Replace((apiKey ?? string.Empty).Trim(' ', '\t', '\n', '\r', '\f'), string.Empty).Trim(' ', '\t', '\n', '\r', '\f');
        if (key.Length == 0)
        {
            throw new SupertextException(SupertextErrorCodes.MissingApiKey);
        }
        return "Bearer " + key;
    }

    /// <summary>SHA-256 (lower-case hex) of the key as <see cref="AuthHeader"/> sends it; empty for a blank key.</summary>
    public static string FingerprintOf(string? apiKey)
    {
        string header;
        try
        {
            header = AuthHeader(apiKey);
        }
        catch (SupertextException)
        {
            return string.Empty;
        }
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(header["Bearer ".Length..]))).ToLowerInvariant();
    }

    /// <summary>Splits segments into requests (spec/v2/batching.json).</summary>
    public static IReadOnlyList<PlannedRequest> PlanRequests(IEnumerable<KeyValuePair<string, Segment>> segments, int maxCharacters = DefaultMaxTextCharacters)
    {
        ArgumentNullException.ThrowIfNull(segments);
        var plain = new List<KeyValuePair<string, Segment>>();
        var html = new List<KeyValuePair<string, Segment>>();
        var oversized = new List<KeyValuePair<string, Segment>>();
        foreach (var pair in segments)
        {
            if (V1Client.IsBlank(pair.Value.Text))
            {
                continue;
            }
            (CodePoints(pair.Value.Text) > maxCharacters ? oversized : pair.Value.Html ? html : plain).Add(pair);
        }
        var result = new List<PlannedRequest>();
        foreach (var (kind, list) in new[] { ("text", plain), ("html", html) })
        {
            var current = new List<string>();
            long size = 0;
            foreach (var pair in list)
            {
                var length = CodePoints(pair.Value.Text);
                if (current.Count > 0 && size + length > maxCharacters)
                {
                    result.Add(new PlannedRequest(kind, current));
                    current = [];
                    size = 0;
                }
                current.Add(pair.Key);
                size += length;
            }
            if (current.Count > 0)
            {
                result.Add(new PlannedRequest(kind, current));
            }
        }
        foreach (var batch in V1Client.Batches(oversized, V1Client.DefaultMaxCharacters))
        {
            result.Add(new PlannedRequest("file", batch.Select(p => p.Key).ToList()));
        }
        return result;
    }

    // ---- account and features

    /// <summary>The workspace and key behind the API key. Cost-free.</summary>
    public async Task<Account> GetAccountAsync(CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Get, "account", null, cancellationToken).ConfigureAwait(false);
        var r = o.RootElement;
        return new Account(Text(r, "workspace_id"), Text(r, "workspace_name"), Text(r, "api_key_name"), Text(r, "api_key_prefix"), Text(r, "api_key_expires_at"));
    }

    /// <summary>The language pairs and their features, optionally filtered. Cost-free.</summary>
    public async Task<IReadOnlyList<FeatureSupport>> GetFeaturesAsync(string? sourceLang = null, string? targetLang = null, CancellationToken cancellationToken = default)
    {
        var query = new List<string>();
        if (!string.IsNullOrEmpty(sourceLang))
        {
            query.Add("source_lang=" + Uri.EscapeDataString(sourceLang));
        }
        if (!string.IsNullOrEmpty(targetLang))
        {
            query.Add("target_lang=" + Uri.EscapeDataString(targetLang));
        }
        using var o = await JsonAsync(HttpMethod.Get, query.Count == 0 ? "features" : "features?" + string.Join('&', query), null, cancellationToken).ConfigureAwait(false);
        var result = new List<FeatureSupport>();
        if (o.RootElement.TryGetProperty("supported_features", out var list) && list.ValueKind == JsonValueKind.Array)
        {
            foreach (var item in list.EnumerateArray())
            {
                if (TextOrNull(item, "source_lang") is { } s && TextOrNull(item, "target_lang") is { } t)
                {
                    result.Add(new FeatureSupport(s, t, Strings(item, "features")));
                }
            }
        }
        return result;
    }

    /// <summary>Throws unless the key is accepted (<c>GET account</c>).</summary>
    public async Task ValidateApiKeyAsync(CancellationToken cancellationToken = default) =>
        await SendAsync(HttpMethod.Get, "account", null, cancellationToken).ConfigureAwait(false);

    /// <summary>The automatic key check (spec/v2/api-key-check.json). Never throws.</summary>
    public async Task<ApiKeyCheck> CheckApiKeyAsync(CancellationToken cancellationToken = default)
    {
        var checkedAt = ApiKeyCheck.IsoSeconds(clock.GetUtcNow());
        var fingerprint = FingerprintOf(apiKey);
        if (fingerprint.Length == 0)
        {
            return new ApiKeyCheck(ApiKeyCheckStatus.Missing, checkedAt, null, null, string.Empty);
        }
        try
        {
            var timeout = ApiKeyCheck.Timeout < options.RequestTimeout ? ApiKeyCheck.Timeout : options.RequestTimeout;
            var response = await SendAsync(HttpMethod.Get, "account", null, cancellationToken, timeout).ConfigureAwait(false);
            return new ApiKeyCheck(ApiKeyCheckStatus.Ok, checkedAt, response.Status, null, fingerprint);
        }
        catch (Exception e) when (e is not OperationCanceledException || !cancellationToken.IsCancellationRequested)
        {
            return KeyCheckFromException(e, checkedAt, fingerprint);
        }
    }

    /// <summary>The key check for a failed <c>GET account</c>.</summary>
    public static ApiKeyCheck KeyCheckFromException(Exception error, string checkedAt, string fingerprint)
    {
        if (error is not SupertextException e)
        {
            return new ApiKeyCheck(ApiKeyCheckStatus.Error, checkedAt, null, null, fingerprint);
        }
        var errorCode = string.IsNullOrEmpty(e.ApiErrorCode) ? null : e.ApiErrorCode.Length > 100 ? e.ApiErrorCode[..100] : e.ApiErrorCode;
        var status = e.Code == SupertextErrorCodes.MissingApiKey ? ApiKeyCheckStatus.Missing
            : e.Status is 401 or 403 ? ApiKeyCheckStatus.Invalid
            : e.Status is null or >= 500 ? ApiKeyCheckStatus.Unreachable
            : ApiKeyCheckStatus.Error;
        return new ApiKeyCheck(status, checkedAt, e.Status, errorCode, fingerprint);
    }

    // ---- text

    /// <summary>One <c>POST translate/ai/text</c>: the translations in input order. Codes are sent as given.</summary>
    public async Task<TextTranslation> TranslateTextAsync(IReadOnlyList<string> texts, string targetLang, string? sourceLang = null,
        Politeness politeness = Politeness.Default, IReadOnlyDictionary<string, string>? glossary = null, TagHandling tagHandling = TagHandling.None,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(texts);
        var body = TextPayload(texts, targetLang, sourceLang, politeness, glossary, tagHandling);
        using var o = await JsonAsync(HttpMethod.Post, "translate/ai/text", JsonContent(body), cancellationToken).ConfigureAwait(false);
        var r = o.RootElement;
        var translations = Strings(r, "translated_text");
        if (!r.TryGetProperty("translated_text", out var raw) || raw.ValueKind != JsonValueKind.Array || translations.Count != texts.Count)
        {
            throw new SupertextException(SupertextErrorCodes.IncompleteResponse, detail: $"expected {texts.Count} translations");
        }
        return new TextTranslation(translations, TextOrNull(r, "detected_source_lang"), StringMap(r, "enforced_terms"), TextOrNull(r, "request_id"));
    }

    /// <summary>What <see cref="TranslateTextAsync"/> would cost (a free dry run).</summary>
    public async Task<Quote> QuoteTextAsync(IReadOnlyList<string> texts, string targetLang, string? sourceLang = null,
        Politeness politeness = Politeness.Default, IReadOnlyDictionary<string, string>? glossary = null, TagHandling tagHandling = TagHandling.None,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(texts);
        using var o = await JsonAsync(HttpMethod.Post, "translate/ai/text/quote", JsonContent(TextPayload(texts, targetLang, sourceLang, politeness, glossary, tagHandling)), cancellationToken).ConfigureAwait(false);
        return ToQuote(o.RootElement);
    }

    /// <summary>
    /// Translates keyed texts (spec/v2/batching.json): the same keys in input order, blanks unchanged.
    /// Up to 10,000 characters per request; a longer segment goes through an HTML file.
    /// </summary>
    public async Task<IReadOnlyDictionary<string, string>> TranslateTextsAsync(IEnumerable<KeyValuePair<string, Segment>> segments, string targetLang,
        string? sourceLang = null, Politeness politeness = Politeness.Default, IReadOnlyDictionary<string, string>? glossary = null,
        int maxCharacters = DefaultMaxTextCharacters, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(segments);
        Required(targetLang);
        var input = segments.ToList();
        var result = new TranslationResult(input);
        var lookup = input.ToDictionary(p => p.Key, p => p.Value);
        foreach (var planned in PlanRequests(input, maxCharacters))
        {
            var batch = planned.Keys.Select(k => lookup[k]).ToList();
            if (planned.Kind == "file")
            {
                var html = await TranslateHtmlAsync(HtmlDocument.Build(batch), targetLang, sourceLang, politeness, glossary, cancellationToken).ConfigureAwait(false);
                var parsed = HtmlDocument.Parse(html, batch);
                var missing = planned.Keys.Where((_, i) => parsed[i] is null).ToList();
                if (missing.Count > 0)
                {
                    throw new SupertextException(SupertextErrorCodes.IncompleteResponse, detail: "missing: " + string.Join(", ", missing));
                }
                for (var i = 0; i < batch.Count; i++)
                {
                    result.Set(planned.Keys[i], parsed[i]!);
                }
            }
            else
            {
                var answer = await TranslateTextAsync(batch.Select(s => s.Text).ToList(), targetLang, sourceLang, politeness, glossary,
                    planned.Kind == "html" ? TagHandling.Html : TagHandling.None, cancellationToken).ConfigureAwait(false);
                for (var i = 0; i < batch.Count; i++)
                {
                    result.Set(planned.Keys[i], answer.Translations[i]);
                }
            }
        }
        return result;
    }

    // ---- AI file translation

    /// <summary>Uploads a document for AI translation; returns the file id.</summary>
    public async Task<string> SubmitFileAsync(byte[] content, string fileName, string targetLang, string? sourceLang = null,
        Politeness politeness = Politeness.Default, IReadOnlyDictionary<string, string>? glossary = null, bool? useOcr = null,
        CancellationToken cancellationToken = default)
    {
        var form = FileForm(content, fileName, targetLang, sourceLang, politeness, glossary, useOcr);
        using var o = await JsonAsync(HttpMethod.Post, "translate/ai/file", form, cancellationToken).ConfigureAwait(false);
        return TextOrNull(o.RootElement, "file_id") ?? throw new SupertextException(SupertextErrorCodes.IncompleteResponse, detail: "no file_id");
    }

    /// <summary>The status of an AI file translation.</summary>
    public async Task<FileStatus> GetFileStatusAsync(string fileId, CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Get, FilePath(fileId) + "/status", null, cancellationToken).ConfigureAwait(false);
        var r = o.RootElement;
        return new FileStatus(Text(r, "status"), TextOrNull(r, "error"), IntOrNull(r, "estimated_duration_left_in_seconds"), TextOrNull(r, "detected_source_lang"));
    }

    /// <summary>Polls until <c>done</c>; throws <c>translation_error</c>, <c>file_deleted</c> or <c>timeout</c>.</summary>
    public async Task<FileStatus> WaitForFileAsync(string fileId, CancellationToken cancellationToken = default)
    {
        var started = clock.GetTimestamp();
        while (true)
        {
            var status = await GetFileStatusAsync(fileId, cancellationToken).ConfigureAwait(false);
            if (status.Status == "done")
            {
                return status;
            }
            if (SupertextException.ForStatusValue("file", status.Status, status.Error) is { } error)
            {
                throw error;
            }
            if (clock.GetElapsedTime(started) + options.PollInterval > options.Timeout)
            {
                throw new SupertextException(SupertextErrorCodes.Timeout);
            }
            await sleep(options.PollInterval, cancellationToken).ConfigureAwait(false);
        }
    }

    /// <summary>The translated document, or null while it isn't ready (HTTP 202). Available for 24 hours.</summary>
    public async Task<DownloadedFile?> DownloadFileAsync(string fileId, CancellationToken cancellationToken = default) =>
        Download(await SendAsync(HttpMethod.Get, FilePath(fileId) + "/translation", null, cancellationToken).ConfigureAwait(false));

    /// <summary>Deletes the document and its translation. Never throws.</summary>
    public async Task DeleteFileAsync(string fileId, CancellationToken cancellationToken = default)
    {
        try
        {
            await SendAsync(HttpMethod.Delete, FilePath(fileId), null, cancellationToken).ConfigureAwait(false);
        }
        catch (Exception e) when (e is SupertextException or OperationCanceledException)
        {
            // Best effort: files expire after 24 hours anyway.
        }
    }

    /// <summary>Upload, wait, download, and always delete.</summary>
    public async Task<DownloadedFile> TranslateFileAsync(byte[] content, string fileName, string targetLang, string? sourceLang = null,
        Politeness politeness = Politeness.Default, IReadOnlyDictionary<string, string>? glossary = null, bool? useOcr = null,
        CancellationToken cancellationToken = default)
    {
        var fileId = await SubmitFileAsync(content, fileName, targetLang, sourceLang, politeness, glossary, useOcr, cancellationToken).ConfigureAwait(false);
        try
        {
            await WaitForFileAsync(fileId, cancellationToken).ConfigureAwait(false);
            var file = await DownloadFileAsync(fileId, cancellationToken).ConfigureAwait(false);
            if (file is null || file.Content.Length == 0)
            {
                throw new SupertextException(SupertextErrorCodes.IncompleteResponse, detail: "empty document");
            }
            return file;
        }
        finally
        {
            await DeleteFileAsync(fileId, CancellationToken.None).ConfigureAwait(false);
        }
    }

    /// <summary>One HTML document through the file endpoint (as <c>content.html</c>).</summary>
    public async Task<string> TranslateHtmlAsync(string html, string targetLang, string? sourceLang = null,
        Politeness politeness = Politeness.Default, IReadOnlyDictionary<string, string>? glossary = null, CancellationToken cancellationToken = default)
    {
        var file = await TranslateFileAsync(Encoding.UTF8.GetBytes(html), "content.html", targetLang, sourceLang, politeness, glossary, null, cancellationToken).ConfigureAwait(false);
        return Encoding.UTF8.GetString(file.Content);
    }

    /// <summary>What translating a document would cost.</summary>
    public async Task<Quote> QuoteFileAsync(byte[] content, string fileName, string targetLang, string? sourceLang = null,
        Politeness politeness = Politeness.Default, IReadOnlyDictionary<string, string>? glossary = null, bool? useOcr = null,
        CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Post, "translate/ai/file/quote", FileForm(content, fileName, targetLang, sourceLang, politeness, glossary, useOcr), cancellationToken).ConfigureAwait(false);
        return ToQuote(o.RootElement);
    }

    // ---- language detection

    /// <summary>The language of a text (the first 500 characters are read). Empty when none was found.</summary>
    public async Task<IReadOnlyList<DetectedLanguage>> DetectLanguageAsync(string text, CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Post, "detect-languages/text", JsonContent(new Dictionary<string, object?> { ["text"] = text }), cancellationToken).ConfigureAwait(false);
        return Detected(o.RootElement);
    }

    /// <summary>What a detection would cost.</summary>
    public async Task<Quote> QuoteDetectionAsync(string text, CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Post, "detect-languages/text/quote", JsonContent(new Dictionary<string, object?> { ["text"] = text }), cancellationToken).ConfigureAwait(false);
        return ToQuote(o.RootElement);
    }

    /// <summary>The language of a document.</summary>
    public async Task<IReadOnlyList<DetectedLanguage>> DetectFileLanguageAsync(byte[] content, string fileName, CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Post, "detect-languages/file", Multipart([], content, fileName), cancellationToken).ConfigureAwait(false);
        return Detected(o.RootElement);
    }

    /// <summary>What detecting a document's language would cost.</summary>
    public async Task<Quote> QuoteFileDetectionAsync(byte[] content, string fileName, CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Post, "detect-languages/file/quote", Multipart([], content, fileName), cancellationToken).ConfigureAwait(false);
        return ToQuote(o.RootElement);
    }

    // ---- human review ("fused")

    /// <summary>Orders a reviewed translation of a text; the source language is required. Charged when accepted.</summary>
    public async Task<FusedOrder> OrderFusedTextAsync(string text, string sourceLang, string targetLang, Politeness politeness = Politeness.Default,
        string? briefing = null, string? idempotencyKey = null, CancellationToken cancellationToken = default)
    {
        var extra = string.IsNullOrEmpty(idempotencyKey) ? null : new Dictionary<string, string> { ["Idempotency-Key"] = idempotencyKey };
        using var o = await JsonAsync(HttpMethod.Post, "translate/fused/text", JsonContent(FusedPayload(text, sourceLang, targetLang, politeness, briefing)), cancellationToken, extra).ConfigureAwait(false);
        return ToFusedOrder(o.RootElement);
    }

    /// <summary>The status of a human-review text order.</summary>
    public async Task<FusedStatus> GetFusedTextStatusAsync(string translationId, CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Get, "translate/fused/text/" + Uri.EscapeDataString(translationId) + "/status", null, cancellationToken).ConfigureAwait(false);
        return ToFusedStatus(o.RootElement);
    }

    /// <summary>The reviewed text, or null while it isn't delivered yet (HTTP 202).</summary>
    public async Task<string?> GetFusedTextAsync(string translationId, CancellationToken cancellationToken = default)
    {
        var response = await SendAsync(HttpMethod.Get, "translate/fused/text/" + Uri.EscapeDataString(translationId) + "/translation", null, cancellationToken).ConfigureAwait(false);
        if (response.Status == 202)
        {
            return null;
        }
        using var o = Parse(response.Body);
        return o.RootElement.TryGetProperty("translated_text", out var v) && v.ValueKind == JsonValueKind.String
            ? v.GetString()!
            : throw new SupertextException(SupertextErrorCodes.IncompleteResponse, detail: "no translated_text");
    }

    /// <summary>What a human-review text order would cost and how long it would take.</summary>
    public async Task<FusedQuote> QuoteFusedTextAsync(string text, string sourceLang, string targetLang, Politeness politeness = Politeness.Default,
        string? briefing = null, CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Post, "translate/fused/text/quote", JsonContent(FusedPayload(text, sourceLang, targetLang, politeness, briefing)), cancellationToken).ConfigureAwait(false);
        return ToFusedQuote(o.RootElement);
    }

    /// <summary>Orders a reviewed translation of a document; it comes back in its own format (HTML as HTML), a PDF as DOCX.</summary>
    public async Task<FusedOrder> OrderFusedFileAsync(byte[] content, string fileName, string sourceLang, string targetLang,
        Politeness politeness = Politeness.Default, string? briefing = null, bool? useOcr = null, CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Post, "translate/fused/file", FusedForm(content, fileName, sourceLang, targetLang, politeness, briefing, useOcr), cancellationToken).ConfigureAwait(false);
        return ToFusedOrder(o.RootElement);
    }

    /// <summary>The status of a human-review document order.</summary>
    public async Task<FusedStatus> GetFusedFileStatusAsync(string translationId, CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Get, "translate/fused/file/" + Uri.EscapeDataString(translationId) + "/status", null, cancellationToken).ConfigureAwait(false);
        return ToFusedStatus(o.RootElement);
    }

    /// <summary>The reviewed document, or null until a reviewer delivers (HTTP 202).</summary>
    public async Task<DownloadedFile?> DownloadFusedFileAsync(string translationId, CancellationToken cancellationToken = default) =>
        Download(await SendAsync(HttpMethod.Get, "translate/fused/file/" + Uri.EscapeDataString(translationId) + "/translation", null, cancellationToken).ConfigureAwait(false));

    /// <summary>What a human-review document order would cost and how long it would take.</summary>
    public async Task<FusedQuote> QuoteFusedFileAsync(byte[] content, string fileName, string sourceLang, string targetLang,
        Politeness politeness = Politeness.Default, string? briefing = null, bool? useOcr = null, CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Post, "translate/fused/file/quote", FusedForm(content, fileName, sourceLang, targetLang, politeness, briefing, useOcr), cancellationToken).ConfigureAwait(false);
        return ToFusedQuote(o.RootElement);
    }

    // ---- webhooks

    /// <summary>This key's webhooks.</summary>
    public async Task<IReadOnlyList<Webhook>> ListWebhooksAsync(CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Get, "webhooks", null, cancellationToken).ConfigureAwait(false);
        return o.RootElement.TryGetProperty("items", out var items) && items.ValueKind == JsonValueKind.Array
            ? items.EnumerateArray().Select(i => ToWebhook(i, false)).ToList()
            : [];
    }

    /// <summary>Registers a webhook; the result's secret is shown only once: store it.</summary>
    public async Task<Webhook> CreateWebhookAsync(string url, IReadOnlyList<string> eventTypes, string? description = null, CancellationToken cancellationToken = default)
    {
        var body = new Dictionary<string, object?> { ["url"] = url, ["event_types"] = eventTypes };
        if (description is not null)
        {
            body["description"] = description;
        }
        using var o = await JsonAsync(HttpMethod.Post, "webhooks", JsonContent(body), cancellationToken).ConfigureAwait(false);
        return ToWebhook(o.RootElement, true);
    }

    /// <summary>One webhook.</summary>
    public async Task<Webhook> GetWebhookAsync(string webhookId, CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Get, "webhooks/" + Uri.EscapeDataString(webhookId), null, cancellationToken).ConfigureAwait(false);
        return ToWebhook(o.RootElement, false);
    }

    /// <summary>Changes only the fields given; <paramref name="clearDescription"/> sends description null.</summary>
    public async Task<Webhook> UpdateWebhookAsync(string webhookId, string? url = null, IReadOnlyList<string>? eventTypes = null, string? description = null,
        bool? enabled = null, bool clearDescription = false, CancellationToken cancellationToken = default)
    {
        var body = new Dictionary<string, object?>();
        if (url is not null)
        {
            body["url"] = url;
        }
        if (eventTypes is not null)
        {
            body["event_types"] = eventTypes;
        }
        if (description is not null || clearDescription)
        {
            body["description"] = description;
        }
        if (enabled is not null)
        {
            body["enabled"] = enabled;
        }
        using var o = await JsonAsync(HttpMethod.Patch, "webhooks/" + Uri.EscapeDataString(webhookId), JsonContent(body), cancellationToken).ConfigureAwait(false);
        return ToWebhook(o.RootElement, false);
    }

    /// <summary>Deletes a webhook.</summary>
    public async Task DeleteWebhookAsync(string webhookId, CancellationToken cancellationToken = default) =>
        await SendAsync(HttpMethod.Delete, "webhooks/" + Uri.EscapeDataString(webhookId), null, cancellationToken).ConfigureAwait(false);

    /// <summary>Sends a test event (at most one per 5 seconds).</summary>
    public async Task<WebhookTestResult> TestWebhookAsync(string webhookId, CancellationToken cancellationToken = default)
    {
        using var o = await JsonAsync(HttpMethod.Post, "webhooks/" + Uri.EscapeDataString(webhookId) + "/test", null, cancellationToken).ConfigureAwait(false);
        var r = o.RootElement;
        return new WebhookTestResult(r.TryGetProperty("delivered", out var d) && d.ValueKind == JsonValueKind.True, IntOrNull(r, "status_code"), TextOrNull(r, "error"), IntOrNull(r, "duration_ms") ?? 0);
    }

    // ---- HTTP

    private sealed record Response(int Status, byte[] Body, string? ContentDisposition)
    {
        public string Text => Encoding.UTF8.GetString(Body);
    }

    private sealed record Payload(byte[] Bytes, string ContentType);

    private async Task<JsonDocument> JsonAsync(HttpMethod method, string path, Payload? body, CancellationToken cancellationToken, Dictionary<string, string>? extra = null)
    {
        var response = await SendAsync(method, path, body, cancellationToken, null, extra).ConfigureAwait(false);
        return Parse(response.Body);
    }

    private static JsonDocument Parse(byte[] body)
    {
        try
        {
            var doc = JsonDocument.Parse(body);
            if (doc.RootElement.ValueKind == JsonValueKind.Object)
            {
                return doc;
            }
            doc.Dispose();
        }
        catch (JsonException)
        {
            // Not JSON: treated as an empty object.
        }
        return JsonDocument.Parse("{}");
    }

    private async Task<Response> SendAsync(HttpMethod method, string path, Payload? body, CancellationToken cancellationToken,
        TimeSpan? requestTimeout = null, Dictionary<string, string>? extra = null)
    {
        var timeoutAfter = requestTimeout ?? options.RequestTimeout;
        var authorization = AuthHeader(apiKey);
        var key = authorization["Bearer ".Length..];
        var uri = new Uri(baseUri, path);
        for (var attempt = 0; ; attempt++)
        {
            using var request = new HttpRequestMessage(method, uri);
            if (body is not null)
            {
                request.Content = new ByteArrayContent(body.Bytes);
                request.Content.Headers.TryAddWithoutValidation("Content-Type", body.ContentType);
            }
            if (extra is not null)
            {
                foreach (var (name, value) in extra)
                {
                    request.Headers.TryAddWithoutValidation(name, value);
                }
            }
            request.Headers.TryAddWithoutValidation("Authorization", authorization);
            request.Headers.TryAddWithoutValidation("Accept", "application/json, application/problem+json");
            request.Headers.TryAddWithoutValidation("User-Agent", userAgent);

            int status;
            byte[] bytes;
            string? retryAfter = null;
            string? disposition = null;
            using (var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken))
            {
                timeout.CancelAfter(timeoutAfter);
                try
                {
                    using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, timeout.Token).ConfigureAwait(false);
                    status = (int)response.StatusCode;
                    if (response.Headers.NonValidated.TryGetValues("Retry-After", out var values))
                    {
                        retryAfter = values.FirstOrDefault();
                    }
                    if (response.Content.Headers.NonValidated.TryGetValues("Content-Disposition", out var cd))
                    {
                        disposition = cd.FirstOrDefault();
                    }
                    bytes = await response.Content.ReadAsByteArrayAsync(timeout.Token).ConfigureAwait(false);
                }
                catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
                {
                    throw;
                }
                catch (OperationCanceledException e)
                {
                    throw new SupertextException(SupertextErrorCodes.TransportError,
                        detail: $"Request timed out after {timeoutAfter.TotalSeconds.ToString(CultureInfo.InvariantCulture)} s", innerException: e);
                }
                catch (Exception e) when (e is HttpRequestException or IOException or InvalidOperationException)
                {
                    var message = e.Message.Replace(key, "***", StringComparison.Ordinal);
                    throw new SupertextException(SupertextErrorCodes.TransportError, detail: message, innerException: message == e.Message ? e : null);
                }
            }
            if (status is >= 200 and < 300)
            {
                return new Response(status, bytes, disposition);
            }
            if (status == 429 && attempt < options.MaxRetries)
            {
                await sleep(TimeSpan.FromMilliseconds(V1Client.RetryDelayMs(attempt, retryAfter)), cancellationToken).ConfigureAwait(false);
                continue;
            }
            throw SupertextException.ForResponse(status, Encoding.UTF8.GetString(bytes).Replace(key, "***", StringComparison.Ordinal));
        }
    }

    // ---- payloads

    private static string Required(string? code)
    {
        var value = (code ?? string.Empty).Trim(' ', '\t', '\n', '\r', '\f');
        return value.Length == 0 ? throw new SupertextException(SupertextErrorCodes.UnsupportedLanguage) : value;
    }

    private static string? PolitenessValue(Politeness politeness) => politeness switch
    {
        Politeness.More => "more",
        Politeness.Less => "less",
        _ => null,
    };

    private static Dictionary<string, object?> TextPayload(IReadOnlyList<string> texts, string targetLang, string? sourceLang, Politeness politeness,
        IReadOnlyDictionary<string, string>? glossary, TagHandling tagHandling)
    {
        var body = new Dictionary<string, object?> { ["text"] = texts, ["target_lang"] = Required(targetLang) };
        var source = (sourceLang ?? string.Empty).Trim(' ', '\t', '\n', '\r', '\f');
        if (source.Length > 0)
        {
            body["source_lang"] = source;
        }
        if (PolitenessValue(politeness) is { } p)
        {
            body["politeness"] = p;
        }
        if (glossary is { Count: > 0 })
        {
            body["glossary"] = glossary;
        }
        if (tagHandling != TagHandling.None)
        {
            body["tag_handling"] = tagHandling == TagHandling.Html ? "html" : "xml";
        }
        return body;
    }

    private static Payload FileForm(byte[] content, string fileName, string targetLang, string? sourceLang, Politeness politeness,
        IReadOnlyDictionary<string, string>? glossary, bool? useOcr)
    {
        var fields = new List<(string, string)> { ("target_lang", Required(targetLang)) };
        var source = (sourceLang ?? string.Empty).Trim(' ', '\t', '\n', '\r', '\f');
        if (source.Length > 0)
        {
            fields.Add(("source_lang", source));
        }
        if (PolitenessValue(politeness) is { } p)
        {
            fields.Add(("politeness", p));
        }
        if (glossary is { Count: > 0 })
        {
            fields.Add(("glossary", JsonSerializer.Serialize(glossary, JsonOptions)));
        }
        if (useOcr is not null)
        {
            fields.Add(("use_ocr", useOcr.Value ? "true" : "false"));
        }
        return Multipart(fields, content, fileName);
    }

    private static Dictionary<string, object?> FusedPayload(string text, string sourceLang, string targetLang, Politeness politeness, string? briefing)
    {
        var body = new Dictionary<string, object?> { ["text"] = text, ["source_lang"] = Required(sourceLang), ["target_lang"] = Required(targetLang) };
        if (PolitenessValue(politeness) is { } p)
        {
            body["politeness"] = p;
        }
        if (!string.IsNullOrEmpty(briefing))
        {
            body["briefing"] = briefing;
        }
        return body;
    }

    private static Payload FusedForm(byte[] content, string fileName, string sourceLang, string targetLang, Politeness politeness, string? briefing, bool? useOcr)
    {
        var fields = new List<(string, string)> { ("target_lang", Required(targetLang)), ("source_lang", Required(sourceLang)) };
        if (PolitenessValue(politeness) is { } p)
        {
            fields.Add(("politeness", p));
        }
        if (!string.IsNullOrEmpty(briefing))
        {
            fields.Add(("briefing", briefing));
        }
        if (useOcr is not null)
        {
            fields.Add(("use_ocr", useOcr.Value ? "true" : "false"));
        }
        return Multipart(fields, content, fileName);
    }

    private static readonly JsonSerializerOptions JsonOptions = new() { Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping };

    private static Payload JsonContent(Dictionary<string, object?> value) =>
        new(JsonSerializer.SerializeToUtf8Bytes(value, JsonOptions), "application/json");

    private static Payload Multipart(IEnumerable<(string Name, string Value)> fields, byte[] content, string fileName)
    {
        ArgumentNullException.ThrowIfNull(content);
        var boundary = "----supertext-" + Convert.ToHexString(RandomNumberGenerator.GetBytes(12)).ToLowerInvariant();
        using var stream = new MemoryStream();
        void Write(string s)
        {
            var b = Encoding.UTF8.GetBytes(s);
            stream.Write(b, 0, b.Length);
        }
        foreach (var (name, value) in fields)
        {
            Write($"--{boundary}\r\nContent-Disposition: form-data; name=\"{name}\"\r\n\r\n{value}\r\n");
        }
        var safe = UnsafeFileNameChars().Replace(fileName ?? "file", "_");
        Write($"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{safe}\"\r\nContent-Type: {ContentTypeFor(fileName ?? string.Empty)}\r\n\r\n");
        stream.Write(content, 0, content.Length);
        Write($"\r\n--{boundary}--\r\n");
        return new Payload(stream.ToArray(), "multipart/form-data; boundary=" + boundary);
    }

    private static readonly Dictionary<string, string> Types = new(StringComparer.OrdinalIgnoreCase)
    {
        ["html"] = "text/html",
        ["htm"] = "text/html",
        ["txt"] = "text/plain",
        ["srt"] = "application/x-subrip",
        ["pdf"] = "application/pdf",
        ["docx"] = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        ["pptx"] = "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        ["xlsx"] = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    };

    /// <summary>The Content-Type for a file name's extension; else <c>application/octet-stream</c>.</summary>
    public static string ContentTypeFor(string fileName)
    {
        var dot = (fileName ?? string.Empty).LastIndexOf('.');
        return dot >= 0 && Types.TryGetValue(fileName![(dot + 1)..], out var type) ? type : "application/octet-stream";
    }

    /// <summary>The file name of a <c>Content-Disposition</c> header (<c>filename*=UTF-8''…</c> preferred).</summary>
    public static string? FileNameFrom(string? disposition)
    {
        if (string.IsNullOrEmpty(disposition))
        {
            return null;
        }
        var star = FileNameStar().Match(disposition);
        if (star.Success)
        {
            try
            {
                return Uri.UnescapeDataString(star.Groups[1].Value.Trim());
            }
            catch (UriFormatException)
            {
                // fall through
            }
        }
        var plain = FileNamePlain().Match(disposition);
        return plain.Success ? (plain.Groups[1].Success ? plain.Groups[1].Value : plain.Groups[2].Value) : null;
    }

    // ---- answers

    private static string Text(JsonElement o, string name) => TextOrNull(o, name) ?? string.Empty;

    private static string? TextOrNull(JsonElement o, string name) =>
        o.ValueKind == JsonValueKind.Object && o.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String && v.GetString() is { Length: > 0 } s ? s : null;

    private static int? IntOrNull(JsonElement o, string name) =>
        o.ValueKind == JsonValueKind.Object && o.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.Number && v.TryGetInt32(out var i) ? i : null;

    private static List<string> Strings(JsonElement o, string name) =>
        o.ValueKind == JsonValueKind.Object && o.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.Array
            ? v.EnumerateArray().Where(x => x.ValueKind == JsonValueKind.String).Select(x => x.GetString()!).ToList()
            : [];

    private static Dictionary<string, string>? StringMap(JsonElement o, string name) =>
        o.ValueKind == JsonValueKind.Object && o.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.Object
            ? v.EnumerateObject().Where(p => p.Value.ValueKind == JsonValueKind.String).ToDictionary(p => p.Name, p => p.Value.GetString()!)
            : null;

    private static Dictionary<string, double> Prices(JsonElement o) =>
        o.TryGetProperty("prices", out var v) && v.ValueKind == JsonValueKind.Object
            ? v.EnumerateObject().Where(p => p.Value.ValueKind == JsonValueKind.Number).ToDictionary(p => p.Name, p => p.Value.GetDouble())
            : [];

    private static Quote ToQuote(JsonElement o) => new(IntOrNull(o, "character_count") ?? 0, Prices(o));

    private static List<DetectedLanguage> Detected(JsonElement o)
    {
        var result = new List<DetectedLanguage>();
        if (o.TryGetProperty("detected_languages", out var list) && list.ValueKind == JsonValueKind.Array)
        {
            foreach (var d in list.EnumerateArray())
            {
                if (TextOrNull(d, "lang_code") is { } code)
                {
                    double? confidence = d.TryGetProperty("confidence", out var c) && c.ValueKind == JsonValueKind.Number ? c.GetDouble() : null;
                    result.Add(new DetectedLanguage(code, confidence, d.TryGetProperty("supports_translation", out var s) && s.ValueKind == JsonValueKind.True));
                }
            }
        }
        return result;
    }

    private static FusedOrder ToFusedOrder(JsonElement o) => new(
        TextOrNull(o, "translation_id") ?? throw new SupertextException(SupertextErrorCodes.IncompleteResponse, detail: "no translation_id"),
        o.TryGetProperty("briefing_applied", out var b) && b.ValueKind == JsonValueKind.True,
        Text(o, "service_label"),
        TextOrNull(o, "request_id"));

    private static FusedStatus ToFusedStatus(JsonElement o) =>
        new(Text(o, "status"), TextOrNull(o, "detected_source_lang"), IntOrNull(o, "estimated_duration_left_in_seconds") ?? 0, TextOrNull(o, "error"));

    private static FusedQuote ToFusedQuote(JsonElement o) => new(
        Prices(o), IntOrNull(o, "estimated_duration_in_seconds") ?? 0, IntOrNull(o, "word_count") ?? 0, IntOrNull(o, "character_count"),
        o.TryGetProperty("briefing_applied", out var b) && b.ValueKind == JsonValueKind.True, Text(o, "service_label"));

    private static Webhook ToWebhook(JsonElement o, bool withSecret) => new(
        Text(o, "id"), Text(o, "url"), Strings(o, "event_types"), TextOrNull(o, "description"), Text(o, "status"), TextOrNull(o, "disabled_reason"),
        Text(o, "created_at"), TextOrNull(o, "last_delivery_at"), TextOrNull(o, "last_failure_at"), TextOrNull(o, "last_failure_reason"),
        IntOrNull(o, "consecutive_failures") ?? 0, withSecret ? Text(o, "secret") : null);

    private static DownloadedFile? Download(Response response) =>
        response.Status == 202 ? null : new DownloadedFile(response.Body, FileNameFrom(response.ContentDisposition));

    private static string FilePath(string fileId) => "translate/ai/file/" + Uri.EscapeDataString(fileId);

    private static int CodePoints(string s)
    {
        var count = s.Length;
        for (var i = 1; i < s.Length; i++)
        {
            if (char.IsSurrogatePair(s[i - 1], s[i]))
            {
                count--;
            }
        }
        return count;
    }

    [GeneratedRegex(@"^bearer(?:[ \t\n\r\f]+|$)", RegexOptions.IgnoreCase)]
    private static partial Regex BearerPrefix();

    [GeneratedRegex("[\"\\r\\n\\\\]")]
    private static partial Regex UnsafeFileNameChars();

    [GeneratedRegex(@"filename\*\s*=\s*UTF-8''([^;]+)", RegexOptions.IgnoreCase)]
    private static partial Regex FileNameStar();

    [GeneratedRegex(@"filename\s*=\s*(?:""([^""]*)""|([^;\s]+))", RegexOptions.IgnoreCase)]
    private static partial Regex FileNamePlain();
}
