package com.supertext.sdk.v2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** A registered webhook. */
public final class Webhook {
    private final String id;
    private final String url;
    private final List<String> eventTypes;
    private final String description;
    private final String status;
    private final String disabledReason;
    private final String createdAt;
    private final String lastDeliveryAt;
    private final String lastFailureAt;
    private final String lastFailureReason;
    private final int consecutiveFailures;
    private final String secret;

    /**
     * Creates the value.
     *
     * @param id id
     * @param url where events go
     * @param eventTypes subscribed event types
     * @param description your note
     * @param status {@code active} or {@code disabled}
     * @param disabledReason {@code gone} or {@code failing}
     * @param createdAt created
     * @param lastDeliveryAt last delivery
     * @param lastFailureAt last failure
     * @param lastFailureReason e.g. {@code http_500}
     * @param consecutiveFailures failures in a row
     * @param secret the signing secret ({@code whsec_…}), only on the result of create, shown once
     */
    public Webhook(String id, String url, List<String> eventTypes, String description, String status, String disabledReason, String createdAt, String lastDeliveryAt, String lastFailureAt, String lastFailureReason, int consecutiveFailures, String secret) {
        this.id = id;
        this.url = url;
        this.eventTypes = eventTypes == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(eventTypes));
        this.description = description;
        this.status = status;
        this.disabledReason = disabledReason;
        this.createdAt = createdAt;
        this.lastDeliveryAt = lastDeliveryAt;
        this.lastFailureAt = lastFailureAt;
        this.lastFailureReason = lastFailureReason;
        this.consecutiveFailures = consecutiveFailures;
        this.secret = secret;
    }

    /** @return id */
    public String getId() {
        return id;
    }

    /** @return where events go */
    public String getUrl() {
        return url;
    }

    /** @return subscribed event types */
    public List<String> getEventTypes() {
        return eventTypes;
    }

    /** @return your note */
    public String getDescription() {
        return description;
    }

    /** @return {@code active} or {@code disabled} */
    public String getStatus() {
        return status;
    }

    /** @return {@code gone} or {@code failing} */
    public String getDisabledReason() {
        return disabledReason;
    }

    /** @return created */
    public String getCreatedAt() {
        return createdAt;
    }

    /** @return last delivery */
    public String getLastDeliveryAt() {
        return lastDeliveryAt;
    }

    /** @return last failure */
    public String getLastFailureAt() {
        return lastFailureAt;
    }

    /** @return e.g. {@code http_500} */
    public String getLastFailureReason() {
        return lastFailureReason;
    }

    /** @return failures in a row */
    public int getConsecutiveFailures() {
        return consecutiveFailures;
    }

    /** @return the signing secret ({@code whsec_…}), only on the result of create, shown once */
    public String getSecret() {
        return secret;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Webhook)) {
            return false;
        }
        Webhook other = (Webhook) o;
        return Objects.equals(id, other.id)
                && Objects.equals(url, other.url)
                && Objects.equals(eventTypes, other.eventTypes)
                && Objects.equals(description, other.description)
                && Objects.equals(status, other.status)
                && Objects.equals(disabledReason, other.disabledReason)
                && Objects.equals(createdAt, other.createdAt)
                && Objects.equals(lastDeliveryAt, other.lastDeliveryAt)
                && Objects.equals(lastFailureAt, other.lastFailureAt)
                && Objects.equals(lastFailureReason, other.lastFailureReason)
                && consecutiveFailures == other.consecutiveFailures
                && Objects.equals(secret, other.secret);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, url, eventTypes, description, status, disabledReason, createdAt, lastDeliveryAt, lastFailureAt, lastFailureReason, consecutiveFailures, secret);
    }

    @Override
    public String toString() {
        return "Webhook{" + "id=" + id + ", " + "url=" + url + ", " + "eventTypes=" + eventTypes + ", " + "description=" + description + ", " + "status=" + status + ", " + "disabledReason=" + disabledReason + ", " + "createdAt=" + createdAt + ", " + "lastDeliveryAt=" + lastDeliveryAt + ", " + "lastFailureAt=" + lastFailureAt + ", " + "lastFailureReason=" + lastFailureReason + ", " + "consecutiveFailures=" + consecutiveFailures + "}";
    }
}
