package com.supertext.sdk.v2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** One request of {@code translateTexts}: kind {@code text}, {@code html} or {@code file}. */
public final class PlannedRequest {
    private final String kind;
    private final List<String> keys;

    /**
     * Creates the value.
     *
     * @param kind {@code text}, {@code html} or {@code file}
     * @param keys the segment keys, in order
     */
    public PlannedRequest(String kind, List<String> keys) {
        this.kind = kind;
        this.keys = keys == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(keys));
    }

    /** @return {@code text}, {@code html} or {@code file} */
    public String getKind() {
        return kind;
    }

    /** @return the segment keys, in order */
    public List<String> getKeys() {
        return keys;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof PlannedRequest)) {
            return false;
        }
        PlannedRequest other = (PlannedRequest) o;
        return Objects.equals(kind, other.kind)
                && Objects.equals(keys, other.keys);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, keys);
    }

    @Override
    public String toString() {
        return "PlannedRequest{" + "kind=" + kind + ", " + "keys=" + keys + "}";
    }
}
