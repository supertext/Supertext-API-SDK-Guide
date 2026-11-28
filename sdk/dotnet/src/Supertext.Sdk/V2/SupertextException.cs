using System.Text.Json;
using System.Text.RegularExpressions;

namespace Supertext.Sdk.V2;

/// <summary>The error codes of the v2 client: fixed strings shared by all Supertext SDKs.</summary>
public static class SupertextErrorCodes
{
    /// <summary>No key configured; nothing was sent.</summary>
    public const string MissingApiKey = "missing_api_key";
    /// <summary>HTTP 401/403.</summary>
    public const string AuthenticationFailure = "authentication_failure";
    /// <summary>HTTP 402: the credit balance doesn't cover the request (<c>Reason</c> insufficient_credit).</summary>
    public const string InsufficientCredit = "insufficient_credit";
    /// <summary>HTTP 422: validation, e.g. a language the API doesn't offer.</summary>
    public const string InvalidRequest = "invalid_request";
    /// <summary>A blank language code; nothing was sent.</summary>
    public const string UnsupportedLanguage = "unsupported_language";
    /// <summary>HTTP 404.</summary>
    public const string NotFound = "not_found";
    /// <summary>HTTP 409, e.g. webhook_limit_reached.</summary>
    public const string Conflict = "conflict";
    /// <summary>HTTP 413.</summary>
    public const string PayloadTooLarge = "payload_too_large";
    /// <summary>HTTP 429 after the retries.</summary>
    public const string TooManyRequests = "too_many_requests";
    /// <summary>HTTP 5xx.</summary>
    public const string ServiceUnavailable = "service_unavailable";
    /// <summary>Any other HTTP status.</summary>
    public const string UnexpectedStatus = "unexpected_status";
    /// <summary>No HTTP answer.</summary>
    public const string TransportError = "transport_error";
    /// <summary>The answer lacks what it should carry.</summary>
    public const string IncompleteResponse = "incomplete_response";
    /// <summary>Status error (AI file) or failed (human review).</summary>
    public const string TranslationError = "translation_error";
    /// <summary>The file was deleted before it could be downloaded.</summary>
    public const string FileDeleted = "file_deleted";
    /// <summary>Waited longer than the timeout.</summary>
    public const string Timeout = "timeout";
    /// <summary>A webhook request that isn't a valid, signed event.</summary>
    public const string InvalidWebhook = "invalid_webhook";
}

/// <summary>
/// Any failure of the v2 client (spec/v2/errors.json). <see cref="Detail"/> is the API's explanation
/// (safe to show), <see cref="ApiErrorCode"/> the problem's <c>code</c>, <see cref="ErrorId"/> its
/// <c>error_id</c> (quote it to support), <see cref="Reason"/> its <c>reason</c>. Never contains the API key.
/// </summary>
public sealed partial class SupertextException : Exception
{
    private static readonly Dictionary<string, string> Messages = new()
    {
        [SupertextErrorCodes.MissingApiKey] = "No Supertext API key is configured.",
        [SupertextErrorCodes.AuthenticationFailure] = "Supertext rejected the API key. Please check it.",
        [SupertextErrorCodes.InsufficientCredit] = "The Supertext credit balance does not cover this request. Please top up.",
        [SupertextErrorCodes.InvalidRequest] = "Supertext rejected the request.",
        [SupertextErrorCodes.UnsupportedLanguage] = "This language has no Supertext language code. Map it to a Supertext language.",
        [SupertextErrorCodes.NotFound] = "Not found at Supertext (expired or already deleted).",
        [SupertextErrorCodes.Conflict] = "Supertext refused the change.",
        [SupertextErrorCodes.PayloadTooLarge] = "The document is too large for Supertext.",
        [SupertextErrorCodes.TooManyRequests] = "Too many requests to Supertext. Please try again shortly.",
        [SupertextErrorCodes.ServiceUnavailable] = "The Supertext service is unavailable.",
        [SupertextErrorCodes.UnexpectedStatus] = "Supertext sent an unexpected HTTP status.",
        [SupertextErrorCodes.TransportError] = "Could not reach Supertext.",
        [SupertextErrorCodes.IncompleteResponse] = "The Supertext answer is incomplete.",
        [SupertextErrorCodes.TranslationError] = "Supertext failed to translate.",
        [SupertextErrorCodes.FileDeleted] = "The Supertext file was deleted before it could be downloaded.",
        [SupertextErrorCodes.Timeout] = "Timed out waiting for the Supertext translation to finish.",
        [SupertextErrorCodes.InvalidWebhook] = "The webhook request is not a valid, signed Supertext event.",
    };

    /// <summary>Creates an error.</summary>
    public SupertextException(string code, int? status = null, string? detail = null, string? apiErrorCode = null,
        string? errorId = null, string? reason = null, Exception? innerException = null)
        : base(BuildMessage(code, status, detail, errorId), innerException)
    {
        Code = code;
        Status = status;
        Detail = string.IsNullOrEmpty(detail) ? null : detail;
        ApiErrorCode = apiErrorCode;
        ErrorId = errorId;
        Reason = reason;
    }

    /// <summary>One of <see cref="SupertextErrorCodes"/>.</summary>
    public string Code { get; }

    /// <summary>The HTTP status, when the error comes from an answer.</summary>
    public int? Status { get; }

    /// <summary>The API's explanation, at most 200 characters.</summary>
    public string? Detail { get; }

    /// <summary>The problem's <c>code</c>, e.g. <c>validation_error</c>.</summary>
    public string? ApiErrorCode { get; }

    /// <summary>The problem's <c>error_id</c>: quote it to Supertext support.</summary>
    public string? ErrorId { get; }

    /// <summary>The problem's <c>reason</c>, e.g. <c>insufficient_credit</c>.</summary>
    public string? Reason { get; }

    private static string BuildMessage(string code, int? status, string? detail, string? errorId)
    {
        var text = Messages.GetValueOrDefault(code, "Supertext request failed.");
        if (status is not null)
        {
            text += $" HTTP {status}.";
        }
        if (!string.IsNullOrEmpty(detail))
        {
            text += " " + detail;
        }
        if (!string.IsNullOrEmpty(errorId))
        {
            text += $" (error id {errorId})";
        }
        return text;
    }

    /// <summary>Maps a non-2xx answer (problem+json) to an error.</summary>
    public static SupertextException ForResponse(int status, string body)
    {
        string? Text(string name)
        {
            try
            {
                using var doc = JsonDocument.Parse(body);
                return doc.RootElement.ValueKind == JsonValueKind.Object && doc.RootElement.TryGetProperty(name, out var v)
                    && v.ValueKind == JsonValueKind.String && v.GetString() is { Length: > 0 } s ? s : null;
            }
            catch (JsonException)
            {
                return null;
            }
        }
        var detail = Cut(Text("detail") ?? Tags().Replace(body, string.Empty));
        var code = status switch
        {
            401 or 403 => SupertextErrorCodes.AuthenticationFailure,
            402 => SupertextErrorCodes.InsufficientCredit,
            404 => SupertextErrorCodes.NotFound,
            409 => SupertextErrorCodes.Conflict,
            413 => SupertextErrorCodes.PayloadTooLarge,
            422 => SupertextErrorCodes.InvalidRequest,
            429 => SupertextErrorCodes.TooManyRequests,
            >= 500 and <= 599 => SupertextErrorCodes.ServiceUnavailable,
            _ => SupertextErrorCodes.UnexpectedStatus,
        };
        return new SupertextException(code, status, detail, Text("code"), Text("error_id"), Text("reason"));
    }

    /// <summary>The error for a polled status, or null: AI file (<c>file</c>) error/deleted, human review (<c>fused</c>) failed.</summary>
    public static SupertextException? ForStatusValue(string kind, string status, string? error = null)
    {
        var detail = Cut(error ?? string.Empty);
        return (kind, status) switch
        {
            ("file", "error") or ("fused", "failed") => new SupertextException(SupertextErrorCodes.TranslationError, detail: detail),
            ("file", "deleted") => new SupertextException(SupertextErrorCodes.FileDeleted),
            _ => null,
        };
    }

    private static string? Cut(string text)
    {
        var trimmed = text.Trim(' ', '\t', '\n', '\r', '\f');
        if (trimmed.Length == 0)
        {
            return null;
        }
        // At most 200 code points.
        var count = 0;
        for (var i = 0; i < trimmed.Length; i++)
        {
            if (count == 200)
            {
                return trimmed[..i];
            }
            if (char.IsHighSurrogate(trimmed[i]) && i + 1 < trimmed.Length && char.IsLowSurrogate(trimmed[i + 1]))
            {
                i++;
            }
            count++;
        }
        return trimmed;
    }

    [GeneratedRegex("<[^>]*>")]
    private static partial Regex Tags();
}
