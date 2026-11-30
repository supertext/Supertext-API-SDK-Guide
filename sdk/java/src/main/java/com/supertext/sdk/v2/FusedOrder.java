package com.supertext.sdk.v2;

import java.util.Objects;

/** An accepted human-review order. */
public final class FusedOrder {
    private final String translationId;
    private final boolean briefingApplied;
    private final String serviceLabel;
    private final String requestId;

    /**
     * Creates the value.
     *
     * @param translationId the order id
     * @param briefingApplied true: Optimisation (with briefing); false: Verification
     * @param serviceLabel for display only
     * @param requestId the request id
     */
    public FusedOrder(String translationId, boolean briefingApplied, String serviceLabel, String requestId) {
        this.translationId = translationId;
        this.briefingApplied = briefingApplied;
        this.serviceLabel = serviceLabel;
        this.requestId = requestId;
    }

    /** @return the order id */
    public String getTranslationId() {
        return translationId;
    }

    /** @return true: Optimisation (with briefing); false: Verification */
    public boolean isBriefingApplied() {
        return briefingApplied;
    }

    /** @return for display only */
    public String getServiceLabel() {
        return serviceLabel;
    }

    /** @return the request id */
    public String getRequestId() {
        return requestId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof FusedOrder)) {
            return false;
        }
        FusedOrder other = (FusedOrder) o;
        return Objects.equals(translationId, other.translationId)
                && briefingApplied == other.briefingApplied
                && Objects.equals(serviceLabel, other.serviceLabel)
                && Objects.equals(requestId, other.requestId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(translationId, briefingApplied, serviceLabel, requestId);
    }

    @Override
    public String toString() {
        return "FusedOrder{" + "translationId=" + translationId + ", " + "briefingApplied=" + briefingApplied + ", " + "serviceLabel=" + serviceLabel + ", " + "requestId=" + requestId + "}";
    }
}
