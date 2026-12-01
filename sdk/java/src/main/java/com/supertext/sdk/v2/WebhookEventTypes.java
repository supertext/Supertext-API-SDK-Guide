package com.supertext.sdk.v2;

/**
 * The event types a webhook can subscribe to ({@code eventTypes} of {@link SupertextClient#createWebhook} and
 * {@link SupertextClient#updateWebhook}), as in Supertext's Webhooks section. There is no wildcard: list each one.
 */
public final class WebhookEventTypes {

    /** An AI file translation finished. {@code data}: {@code file_id}. */
    public static final String AI_FILE_COMPLETED = "translation.ai_file.completed";
    /** An AI file translation failed. {@code data}: {@code file_id}, {@code error}. */
    public static final String AI_FILE_FAILED = "translation.ai_file.failed";
    /** A human-reviewed text ({@link SupertextClient#orderFusedText}) was delivered. {@code data}: {@code translation_id}. */
    public static final String FUSED_TEXT_COMPLETED = "translation.fused_text.completed";
    /** A human-reviewed document ({@link SupertextClient#orderFusedFile}) was delivered. {@code data}: {@code translation_id}. */
    public static final String FUSED_FILE_COMPLETED = "translation.fused_file.completed";
    /** A human-reviewed document failed. {@code data}: {@code translation_id}, {@code error} (generic: see {@link SupertextClient#getFusedFileStatus}). */
    public static final String FUSED_FILE_FAILED = "translation.fused_file.failed";
    /** The wallet balance dropped below its threshold. */
    public static final String WALLET_LOW_BALANCE = "wallet.low_balance";
    /** A wallet top-up was finalised. */
    public static final String WALLET_TOPPED_UP = "wallet.topped_up";
    /** An invoice PDF was issued. */
    public static final String INVOICE_ISSUED = "invoice.issued";
    /** The subscription went past due after a failed payment. */
    public static final String SUBSCRIPTION_PAYMENT_FAILED = "subscription.payment_failed";
    /** The subscription was restored after a payment succeeded. */
    public static final String SUBSCRIPTION_PAYMENT_RECOVERED = "subscription.payment_recovered";
    /** An API key is 30, and again 7, days from its expiry. */
    public static final String API_KEY_EXPIRING = "api_key.expiring";
    /** An API key was revoked. */
    public static final String API_KEY_REVOKED = "api_key.revoked";

    /** What {@link SupertextClient#testWebhook} sends. Not subscribable. */
    public static final String WEBHOOK_TEST = "webhook.test";

    private WebhookEventTypes() {
    }
}
