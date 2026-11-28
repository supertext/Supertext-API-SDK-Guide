package com.supertext.sdk.v2;

import java.util.Objects;

/** A language the detection found. */
public final class DetectedLanguage {
    private final String langCode;
    private final Double confidence;
    private final boolean supportsTranslation;

    /**
     * Creates the value.
     *
     * @param langCode BCP 47 code
     * @param confidence 0 to 1; {@code null} when unknown
     * @param supportsTranslation false when it can't be translated
     */
    public DetectedLanguage(String langCode, Double confidence, boolean supportsTranslation) {
        this.langCode = langCode;
        this.confidence = confidence;
        this.supportsTranslation = supportsTranslation;
    }

    /** @return BCP 47 code */
    public String getLangCode() {
        return langCode;
    }

    /** @return 0 to 1; {@code null} when unknown */
    public Double getConfidence() {
        return confidence;
    }

    /** @return false when it can't be translated */
    public boolean isSupportsTranslation() {
        return supportsTranslation;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DetectedLanguage)) {
            return false;
        }
        DetectedLanguage other = (DetectedLanguage) o;
        return Objects.equals(langCode, other.langCode)
                && Objects.equals(confidence, other.confidence)
                && supportsTranslation == other.supportsTranslation;
    }

    @Override
    public int hashCode() {
        return Objects.hash(langCode, confidence, supportsTranslation);
    }

    @Override
    public String toString() {
        return "DetectedLanguage{" + "langCode=" + langCode + ", " + "confidence=" + confidence + ", " + "supportsTranslation=" + supportsTranslation + "}";
    }
}
