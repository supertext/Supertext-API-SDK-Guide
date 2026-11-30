package com.supertext.sdk.v2;

import java.util.Objects;

/** Status of a human-review order. */
public final class FusedStatus {
    private final String status;
    private final String detectedSourceLang;
    private final int estimatedSecondsLeft;
    private final String error;

    /**
     * Creates the value.
     *
     * @param status {@code in_progress}, {@code completed}, {@code failed}
     * @param detectedSourceLang the source language
     * @param estimatedSecondsLeft negative: the promised time has passed
     * @param error why it failed
     */
    public FusedStatus(String status, String detectedSourceLang, int estimatedSecondsLeft, String error) {
        this.status = status;
        this.detectedSourceLang = detectedSourceLang;
        this.estimatedSecondsLeft = estimatedSecondsLeft;
        this.error = error;
    }

    /** @return {@code in_progress}, {@code completed}, {@code failed} */
    public String getStatus() {
        return status;
    }

    /** @return the source language */
    public String getDetectedSourceLang() {
        return detectedSourceLang;
    }

    /** @return negative: the promised time has passed */
    public int getEstimatedSecondsLeft() {
        return estimatedSecondsLeft;
    }

    /** @return why it failed */
    public String getError() {
        return error;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof FusedStatus)) {
            return false;
        }
        FusedStatus other = (FusedStatus) o;
        return Objects.equals(status, other.status)
                && Objects.equals(detectedSourceLang, other.detectedSourceLang)
                && estimatedSecondsLeft == other.estimatedSecondsLeft
                && Objects.equals(error, other.error);
    }

    @Override
    public int hashCode() {
        return Objects.hash(status, detectedSourceLang, estimatedSecondsLeft, error);
    }

    @Override
    public String toString() {
        return "FusedStatus{" + "status=" + status + ", " + "detectedSourceLang=" + detectedSourceLang + ", " + "estimatedSecondsLeft=" + estimatedSecondsLeft + ", " + "error=" + error + "}";
    }
}
