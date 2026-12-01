package com.supertext.sdk.v2

/**
 * The event types a webhook can subscribe to (`eventTypes` of [SupertextClient.createWebhook] and
 * [SupertextClient.updateWebhook]), as in Supertext's Webhooks section. There is no wildcard: list each one.
 */
public object WebhookEventTypes {
    /** An AI file translation finished. `data`: `file_id`. */
    public const val AI_FILE_COMPLETED: String = "translation.ai_file.completed"

    /** An AI file translation failed. `data`: `file_id`, `error`. */
    public const val AI_FILE_FAILED: String = "translation.ai_file.failed"

    /** A human-reviewed text ([SupertextClient.orderFusedText]) was delivered. `data`: `translation_id`. */
    public const val FUSED_TEXT_COMPLETED: String = "translation.fused_text.completed"

    /** A human-reviewed document ([SupertextClient.orderFusedFile]) was delivered. `data`: `translation_id`. */
    public const val FUSED_FILE_COMPLETED: String = "translation.fused_file.completed"

    /** A human-reviewed document failed. `data`: `translation_id`, `error` (generic: see [SupertextClient.getFusedFileStatus]). */
    public const val FUSED_FILE_FAILED: String = "translation.fused_file.failed"

    /** The wallet balance dropped below its threshold. */
    public const val WALLET_LOW_BALANCE: String = "wallet.low_balance"

    /** A wallet top-up was finalised. */
    public const val WALLET_TOPPED_UP: String = "wallet.topped_up"

    /** An invoice PDF was issued. */
    public const val INVOICE_ISSUED: String = "invoice.issued"

    /** The subscription went past due after a failed payment. */
    public const val SUBSCRIPTION_PAYMENT_FAILED: String = "subscription.payment_failed"

    /** The subscription was restored after a payment succeeded. */
    public const val SUBSCRIPTION_PAYMENT_RECOVERED: String = "subscription.payment_recovered"

    /** An API key is 30, and again 7, days from its expiry. */
    public const val API_KEY_EXPIRING: String = "api_key.expiring"

    /** An API key was revoked. */
    public const val API_KEY_REVOKED: String = "api_key.revoked"

    /** What [SupertextClient.testWebhook] sends. Not subscribable. */
    public const val WEBHOOK_TEST: String = "webhook.test"
}
