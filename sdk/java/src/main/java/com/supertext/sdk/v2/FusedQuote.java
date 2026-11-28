package com.supertext.sdk.v2;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** What a human-review order would cost and how long it would take. */
public final class FusedQuote {
    private final Map<String, Double> prices;
    private final int estimatedDurationSeconds;
    private final int wordCount;
    private final Integer characterCount;
    private final boolean briefingApplied;
    private final String serviceLabel;

    /**
     * Creates the value.
     *
     * @param prices keyed by lower-case currency code
     * @param estimatedDurationSeconds expected delivery time
     * @param wordCount source words priced
     * @param characterCount files only
     * @param briefingApplied Optimisation (true) or Verification
     * @param serviceLabel for display only
     */
    public FusedQuote(Map<String, Double> prices, int estimatedDurationSeconds, int wordCount, Integer characterCount, boolean briefingApplied, String serviceLabel) {
        this.prices = prices == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(prices));
        this.estimatedDurationSeconds = estimatedDurationSeconds;
        this.wordCount = wordCount;
        this.characterCount = characterCount;
        this.briefingApplied = briefingApplied;
        this.serviceLabel = serviceLabel;
    }

    /** @return keyed by lower-case currency code */
    public Map<String, Double> getPrices() {
        return prices;
    }

    /** @return expected delivery time */
    public int getEstimatedDurationSeconds() {
        return estimatedDurationSeconds;
    }

    /** @return source words priced */
    public int getWordCount() {
        return wordCount;
    }

    /** @return files only */
    public Integer getCharacterCount() {
        return characterCount;
    }

    /** @return Optimisation (true) or Verification */
    public boolean isBriefingApplied() {
        return briefingApplied;
    }

    /** @return for display only */
    public String getServiceLabel() {
        return serviceLabel;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof FusedQuote)) {
            return false;
        }
        FusedQuote other = (FusedQuote) o;
        return Objects.equals(prices, other.prices)
                && estimatedDurationSeconds == other.estimatedDurationSeconds
                && wordCount == other.wordCount
                && Objects.equals(characterCount, other.characterCount)
                && briefingApplied == other.briefingApplied
                && Objects.equals(serviceLabel, other.serviceLabel);
    }

    @Override
    public int hashCode() {
        return Objects.hash(prices, estimatedDurationSeconds, wordCount, characterCount, briefingApplied, serviceLabel);
    }

    @Override
    public String toString() {
        return "FusedQuote{" + "prices=" + prices + ", " + "estimatedDurationSeconds=" + estimatedDurationSeconds + ", " + "wordCount=" + wordCount + ", " + "characterCount=" + characterCount + ", " + "briefingApplied=" + briefingApplied + ", " + "serviceLabel=" + serviceLabel + "}";
    }
}
