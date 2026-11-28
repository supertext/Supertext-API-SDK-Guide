package com.supertext.sdk.v2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** The answer of {@code POST translate/ai/text}: one translation per input text, same order. */
public final class TextTranslation {
    private final List<String> translations;
    private final String detectedSourceLang;
    private final Map<String, String> enforcedTerms;
    private final String requestId;

    /**
     * Creates the value.
     *
     * @param translations one translation per input text, same order
     * @param detectedSourceLang the source language used, detected when none was sent; {@code null} if unknown
     * @param enforcedTerms glossary terms applied; {@code null} when no glossary was sent
     * @param requestId the request id; quote it to support
     */
    public TextTranslation(List<String> translations, String detectedSourceLang, Map<String, String> enforcedTerms, String requestId) {
        this.translations = translations == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(translations));
        this.detectedSourceLang = detectedSourceLang;
        this.enforcedTerms = enforcedTerms == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(enforcedTerms));
        this.requestId = requestId;
    }

    /** @return one translation per input text, same order */
    public List<String> getTranslations() {
        return translations;
    }

    /** @return the source language used, detected when none was sent; {@code null} if unknown */
    public String getDetectedSourceLang() {
        return detectedSourceLang;
    }

    /** @return glossary terms applied; {@code null} when no glossary was sent */
    public Map<String, String> getEnforcedTerms() {
        return enforcedTerms;
    }

    /** @return the request id; quote it to support */
    public String getRequestId() {
        return requestId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof TextTranslation)) {
            return false;
        }
        TextTranslation other = (TextTranslation) o;
        return Objects.equals(translations, other.translations)
                && Objects.equals(detectedSourceLang, other.detectedSourceLang)
                && Objects.equals(enforcedTerms, other.enforcedTerms)
                && Objects.equals(requestId, other.requestId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(translations, detectedSourceLang, enforcedTerms, requestId);
    }

    @Override
    public String toString() {
        return "TextTranslation{" + "translations=" + translations + ", " + "detectedSourceLang=" + detectedSourceLang + ", " + "enforcedTerms=" + enforcedTerms + ", " + "requestId=" + requestId + "}";
    }
}
