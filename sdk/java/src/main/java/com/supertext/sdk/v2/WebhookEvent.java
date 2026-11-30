package com.supertext.sdk.v2;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** A verified webhook event. {@link #getId()} is the {@code webhook-id} header: de-duplicate on it. */
public final class WebhookEvent {
    private final String id;
    private final String type;
    private final String timestamp;
    private final Map<String, Object> data;

    /**
     * Creates the value.
     *
     * @param id the webhook-id header
     * @param type the event type
     * @param timestamp when it happened (UTC)
     * @param data the event's data (ids, statuses, amounts)
     */
    public WebhookEvent(String id, String type, String timestamp, Map<String, Object> data) {
        this.id = id;
        this.type = type;
        this.timestamp = timestamp;
        this.data = data == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(data));
    }

    /** @return the webhook-id header */
    public String getId() {
        return id;
    }

    /** @return the event type */
    public String getType() {
        return type;
    }

    /** @return when it happened (UTC) */
    public String getTimestamp() {
        return timestamp;
    }

    /** @return the event's data (ids, statuses, amounts) */
    public Map<String, Object> getData() {
        return data;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof WebhookEvent)) {
            return false;
        }
        WebhookEvent other = (WebhookEvent) o;
        return Objects.equals(id, other.id)
                && Objects.equals(type, other.type)
                && Objects.equals(timestamp, other.timestamp)
                && Objects.equals(data, other.data);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, type, timestamp, data);
    }

    @Override
    public String toString() {
        return "WebhookEvent{" + "id=" + id + ", " + "type=" + type + ", " + "timestamp=" + timestamp + ", " + "data=" + data + "}";
    }
}
