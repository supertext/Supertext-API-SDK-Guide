namespace Supertext.Sdk.V2;

/// <summary>How inline markup in texts is handled.</summary>
public enum TagHandling
{
    /// <summary>Plain text.</summary>
    None,

    /// <summary>XML, parsed strictly.</summary>
    Xml,

    /// <summary>HTML, malformed markup tolerated.</summary>
    Html,
}

/// <summary>Settings of the v2 client.</summary>
public sealed class SupertextClientOptions
{
    /// <summary>Default: the live API. A trailing slash is added if missing.</summary>
    public string BaseUrl { get; init; } = SupertextClient.LiveBaseUrl;

    /// <summary>Wait between status polls. Default 2 s.</summary>
    public TimeSpan PollInterval { get; init; } = TimeSpan.FromSeconds(2);

    /// <summary>Give up waiting for an AI file translation after this long. Default 180 s.</summary>
    public TimeSpan Timeout { get; init; } = TimeSpan.FromSeconds(180);

    /// <summary>Timeout of a single HTTP request. Default 30 s.</summary>
    public TimeSpan RequestTimeout { get; init; } = TimeSpan.FromSeconds(30);

    /// <summary>Retries after HTTP 429. Default 4.</summary>
    public int MaxRetries { get; init; } = 4;

    /// <summary>Appended to the User-Agent, e.g. <c>Umbraco-Supertext-Translation/1.2.0</c>.</summary>
    public string? UserAgent { get; init; }

    /// <summary>Your HttpClient (proxies, tests). Default: one shared instance.</summary>
    public HttpClient? HttpClient { get; init; }

    /// <summary>Sleep implementation (tests).</summary>
    public Func<TimeSpan, CancellationToken, Task>? Sleep { get; init; }

    /// <summary>Clock (tests).</summary>
    public TimeProvider? TimeProvider { get; init; }
}

/// <summary>The answer of <c>POST translate/ai/text</c>: one translation per input text, same order.</summary>
public sealed record TextTranslation(IReadOnlyList<string> Translations, string? DetectedSourceLang, IReadOnlyDictionary<string, string>? EnforcedTerms, string? RequestId);

/// <summary>What a request would cost; prices keyed by lower-case currency code, not rounded to the cent.</summary>
public sealed record Quote(int CharacterCount, IReadOnlyDictionary<string, double> Prices);

/// <summary>Status of an AI file translation: <c>translating</c>, <c>done</c>, <c>error</c>, <c>deleted</c>.</summary>
public sealed record FileStatus(string Status, string? Error, int? EstimatedSecondsLeft, string? DetectedSourceLang);

/// <summary>A downloaded document; the file name comes from <c>Content-Disposition</c> when present.</summary>
public sealed record DownloadedFile(byte[] Content, string? FileName);

/// <summary>A language detection found.</summary>
public sealed record DetectedLanguage(string LangCode, double? Confidence, bool SupportsTranslation);

/// <summary>The workspace and key behind the API key.</summary>
public sealed record Account(string WorkspaceId, string WorkspaceName, string ApiKeyName, string ApiKeyPrefix, string ApiKeyExpiresAt);

/// <summary>One language pair from <c>GET features</c> (<c>supports_politeness</c>, <c>supports_glossary</c>, <c>supports_fused_translation</c>).</summary>
public sealed record FeatureSupport(string SourceLang, string TargetLang, IReadOnlyList<string> Features);

/// <summary>An accepted human-review order. <see cref="BriefingApplied"/>: Optimisation (true) or Verification; the label is for display.</summary>
public sealed record FusedOrder(string TranslationId, bool BriefingApplied, string ServiceLabel, string? RequestId);

/// <summary>Status of a human-review order: <c>in_progress</c>, <c>completed</c>, <c>failed</c>. Negative seconds: the promised time has passed.</summary>
public sealed record FusedStatus(string Status, string? DetectedSourceLang, int EstimatedSecondsLeft, string? Error);

/// <summary>What a human-review order would cost and how long it would take; <see cref="CharacterCount"/> for files only.</summary>
public sealed record FusedQuote(IReadOnlyDictionary<string, double> Prices, int EstimatedDurationSeconds, int WordCount, int? CharacterCount, bool BriefingApplied, string ServiceLabel);

/// <summary>A registered webhook. <see cref="Secret"/> (<c>whsec_…</c>) only on the result of <c>CreateWebhookAsync</c>, shown once.</summary>
public sealed record Webhook(
    string Id,
    string Url,
    IReadOnlyList<string> EventTypes,
    string? Description,
    string Status,
    string? DisabledReason,
    string CreatedAt,
    string? LastDeliveryAt,
    string? LastFailureAt,
    string? LastFailureReason,
    int ConsecutiveFailures,
    string? Secret = null)
{
    /// <summary>Keeps the secret out of logs.</summary>
    public override string ToString() => $"Webhook {{ Id = {Id}, Url = {Url}, Status = {Status} }}";
}

/// <summary>The answer of a test event.</summary>
public sealed record WebhookTestResult(bool Delivered, int? StatusCode, string? Error, int DurationMs);

/// <summary>A verified webhook event. <see cref="Id"/> is the <c>webhook-id</c> header: de-duplicate on it.</summary>
public sealed record WebhookEvent(string Id, string Type, string Timestamp, System.Text.Json.JsonElement Data);

/// <summary>One planned request of <c>TranslateTextsAsync</c>: kind <c>text</c>, <c>html</c> or <c>file</c>.</summary>
public sealed record PlannedRequest(string Kind, IReadOnlyList<string> Keys);
