using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Supertext.Sdk.V2;

/// <summary>Verifies webhook requests the Standard Webhooks way (spec/v2/webhooks.json).</summary>
public static class Webhooks
{
    /// <summary>How far a webhook's timestamp may be from now, either way.</summary>
    public const int ToleranceSeconds = 300;

    /// <summary>
    /// The verified event; throws <see cref="SupertextErrorCodes.InvalidWebhook"/> otherwise. Pass the raw
    /// body exactly as received, before any JSON parsing.
    /// </summary>
    /// <param name="secret">The <c>whsec_…</c> secret from the create answer.</param>
    /// <param name="headers">Request headers; names in any case.</param>
    /// <param name="rawBody">The body as received (signed over its UTF-8 bytes).</param>
    /// <param name="now">Current time (tests); default the system clock.</param>
    public static WebhookEvent Verify(string secret, IEnumerable<KeyValuePair<string, string>> headers, string rawBody, DateTimeOffset? now = null)
    {
        ArgumentNullException.ThrowIfNull(headers);
        var encoded = (secret ?? string.Empty).StartsWith("whsec_", StringComparison.Ordinal) ? secret![6..] : secret ?? string.Empty;
        byte[] key;
        try
        {
            key = encoded.Length > 0 && encoded.Length % 4 == 0 ? Convert.FromBase64String(encoded) : [];
        }
        catch (FormatException)
        {
            throw Invalid();
        }
        if (key.Length == 0)
        {
            throw Invalid();
        }
        string? Header(string name) => headers.Where(h => string.Equals(h.Key, name, StringComparison.OrdinalIgnoreCase)).Select(h => h.Value).FirstOrDefault();
        var id = Header("webhook-id");
        var timestamp = Header("webhook-timestamp");
        var signatures = Header("webhook-signature");
        if (string.IsNullOrEmpty(id) || string.IsNullOrEmpty(timestamp) || signatures is null
            || !timestamp.All(char.IsAsciiDigit) || !long.TryParse(timestamp, out var seconds))
        {
            throw Invalid();
        }
        if (Math.Abs((now ?? DateTimeOffset.UtcNow).ToUnixTimeSeconds() - seconds) > ToleranceSeconds)
        {
            throw Invalid();
        }
        var expected = Encoding.ASCII.GetBytes(Convert.ToBase64String(HMACSHA256.HashData(key, Encoding.UTF8.GetBytes($"{id}.{timestamp}.{rawBody}"))));
        var matched = false;
        foreach (var entry in signatures.Split(' '))
        {
            var comma = entry.IndexOf(',', StringComparison.Ordinal);
            if (comma > 0 && entry[..comma] == "v1"
                && CryptographicOperations.FixedTimeEquals(Encoding.ASCII.GetBytes(entry[(comma + 1)..]), expected))
            {
                matched = true;
            }
        }
        if (!matched)
        {
            throw Invalid();
        }
        try
        {
            using var doc = JsonDocument.Parse(rawBody);
            var root = doc.RootElement;
            if (root.ValueKind != JsonValueKind.Object
                || !root.TryGetProperty("type", out var type) || type.ValueKind != JsonValueKind.String
                || !root.TryGetProperty("timestamp", out var time) || time.ValueKind != JsonValueKind.String)
            {
                throw Invalid();
            }
            var data = root.TryGetProperty("data", out var d) && d.ValueKind == JsonValueKind.Object ? d.Clone() : JsonDocument.Parse("{}").RootElement.Clone();
            return new WebhookEvent(id, type.GetString()!, time.GetString()!, data);
        }
        catch (JsonException)
        {
            throw Invalid();
        }
    }

    private static SupertextException Invalid() => new(SupertextErrorCodes.InvalidWebhook);
}
