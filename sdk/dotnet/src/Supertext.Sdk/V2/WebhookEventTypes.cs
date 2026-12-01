namespace Supertext.Sdk.V2;

/// <summary>
/// The event types a webhook can subscribe to (<c>eventTypes</c> of <see cref="SupertextClient.CreateWebhookAsync"/>
/// and <see cref="SupertextClient.UpdateWebhookAsync"/>), as in Supertext's Webhooks section. There is no wildcard:
/// list each one.
/// </summary>
public static class WebhookEventTypes
{
    /// <summary>An AI file translation finished. <c>data</c>: <c>file_id</c>.</summary>
    public const string AiFileCompleted = "translation.ai_file.completed";
    /// <summary>An AI file translation failed. <c>data</c>: <c>file_id</c>, <c>error</c>.</summary>
    public const string AiFileFailed = "translation.ai_file.failed";
    /// <summary>A human-reviewed text (<see cref="SupertextClient.OrderFusedTextAsync"/>) was delivered. <c>data</c>: <c>translation_id</c>.</summary>
    public const string FusedTextCompleted = "translation.fused_text.completed";
    /// <summary>A human-reviewed document (<see cref="SupertextClient.OrderFusedFileAsync"/>) was delivered. <c>data</c>: <c>translation_id</c>.</summary>
    public const string FusedFileCompleted = "translation.fused_file.completed";
    /// <summary>A human-reviewed document failed. <c>data</c>: <c>translation_id</c>, <c>error</c> (generic: see <see cref="SupertextClient.GetFusedFileStatusAsync"/>).</summary>
    public const string FusedFileFailed = "translation.fused_file.failed";
    /// <summary>The wallet balance dropped below its threshold.</summary>
    public const string WalletLowBalance = "wallet.low_balance";
    /// <summary>A wallet top-up was finalised.</summary>
    public const string WalletToppedUp = "wallet.topped_up";
    /// <summary>An invoice PDF was issued.</summary>
    public const string InvoiceIssued = "invoice.issued";
    /// <summary>The subscription went past due after a failed payment.</summary>
    public const string SubscriptionPaymentFailed = "subscription.payment_failed";
    /// <summary>The subscription was restored after a payment succeeded.</summary>
    public const string SubscriptionPaymentRecovered = "subscription.payment_recovered";
    /// <summary>An API key is 30, and again 7, days from its expiry.</summary>
    public const string ApiKeyExpiring = "api_key.expiring";
    /// <summary>An API key was revoked.</summary>
    public const string ApiKeyRevoked = "api_key.revoked";

    /// <summary>What <see cref="SupertextClient.TestWebhookAsync"/> sends. Not subscribable.</summary>
    public const string WebhookTest = "webhook.test";
}
