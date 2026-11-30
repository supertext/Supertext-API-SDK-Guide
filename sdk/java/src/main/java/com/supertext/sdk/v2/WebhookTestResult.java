package com.supertext.sdk.v2;

import java.util.Objects;

/** The answer of a test event. */
public final class WebhookTestResult {
    private final boolean delivered;
    private final Integer statusCode;
    private final String error;
    private final int durationMs;

    /**
     * Creates the value.
     *
     * @param delivered true when the endpoint answered 2xx
     * @param statusCode the endpoint's status
     * @param error why no answer arrived
     * @param durationMs how long it took
     */
    public WebhookTestResult(boolean delivered, Integer statusCode, String error, int durationMs) {
        this.delivered = delivered;
        this.statusCode = statusCode;
        this.error = error;
        this.durationMs = durationMs;
    }

    /** @return true when the endpoint answered 2xx */
    public boolean isDelivered() {
        return delivered;
    }

    /** @return the endpoint's status */
    public Integer getStatusCode() {
        return statusCode;
    }

    /** @return why no answer arrived */
    public String getError() {
        return error;
    }

    /** @return how long it took */
    public int getDurationMs() {
        return durationMs;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof WebhookTestResult)) {
            return false;
        }
        WebhookTestResult other = (WebhookTestResult) o;
        return delivered == other.delivered
                && Objects.equals(statusCode, other.statusCode)
                && Objects.equals(error, other.error)
                && durationMs == other.durationMs;
    }

    @Override
    public int hashCode() {
        return Objects.hash(delivered, statusCode, error, durationMs);
    }

    @Override
    public String toString() {
        return "WebhookTestResult{" + "delivered=" + delivered + ", " + "statusCode=" + statusCode + ", " + "error=" + error + ", " + "durationMs=" + durationMs + "}";
    }
}
