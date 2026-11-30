package com.supertext.sdk.v2;

import java.util.Objects;

/** Status of an AI file translation. */
public final class FileStatus {
    private final String status;
    private final String error;
    private final Integer estimatedSecondsLeft;
    private final String detectedSourceLang;

    /**
     * Creates the value.
     *
     * @param status {@code translating}, {@code done}, {@code error}, {@code deleted}
     * @param error what went wrong, for {@code error}
     * @param estimatedSecondsLeft time remaining, when known
     * @param detectedSourceLang the source language used
     */
    public FileStatus(String status, String error, Integer estimatedSecondsLeft, String detectedSourceLang) {
        this.status = status;
        this.error = error;
        this.estimatedSecondsLeft = estimatedSecondsLeft;
        this.detectedSourceLang = detectedSourceLang;
    }

    /** @return {@code translating}, {@code done}, {@code error}, {@code deleted} */
    public String getStatus() {
        return status;
    }

    /** @return what went wrong, for {@code error} */
    public String getError() {
        return error;
    }

    /** @return time remaining, when known */
    public Integer getEstimatedSecondsLeft() {
        return estimatedSecondsLeft;
    }

    /** @return the source language used */
    public String getDetectedSourceLang() {
        return detectedSourceLang;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof FileStatus)) {
            return false;
        }
        FileStatus other = (FileStatus) o;
        return Objects.equals(status, other.status)
                && Objects.equals(error, other.error)
                && Objects.equals(estimatedSecondsLeft, other.estimatedSecondsLeft)
                && Objects.equals(detectedSourceLang, other.detectedSourceLang);
    }

    @Override
    public int hashCode() {
        return Objects.hash(status, error, estimatedSecondsLeft, detectedSourceLang);
    }

    @Override
    public String toString() {
        return "FileStatus{" + "status=" + status + ", " + "error=" + error + ", " + "estimatedSecondsLeft=" + estimatedSecondsLeft + ", " + "detectedSourceLang=" + detectedSourceLang + "}";
    }
}
