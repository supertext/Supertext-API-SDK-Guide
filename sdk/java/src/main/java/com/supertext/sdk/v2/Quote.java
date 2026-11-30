package com.supertext.sdk.v2;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** What a request would cost (a free dry run). */
public final class Quote {
    private final int characterCount;
    private final Map<String, Double> prices;

    /**
     * Creates the value.
     *
     * @param characterCount characters metered
     * @param prices keyed by lower-case currency code; not rounded to the cent
     */
    public Quote(int characterCount, Map<String, Double> prices) {
        this.characterCount = characterCount;
        this.prices = prices == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(prices));
    }

    /** @return characters metered */
    public int getCharacterCount() {
        return characterCount;
    }

    /** @return keyed by lower-case currency code; not rounded to the cent */
    public Map<String, Double> getPrices() {
        return prices;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Quote)) {
            return false;
        }
        Quote other = (Quote) o;
        return characterCount == other.characterCount
                && Objects.equals(prices, other.prices);
    }

    @Override
    public int hashCode() {
        return Objects.hash(characterCount, prices);
    }

    @Override
    public String toString() {
        return "Quote{" + "characterCount=" + characterCount + ", " + "prices=" + prices + "}";
    }
}
