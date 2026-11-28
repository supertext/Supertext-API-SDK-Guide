package com.supertext.sdk.v2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** One language pair from {@code GET features}. */
public final class FeatureSupport {
    private final String sourceLang;
    private final String targetLang;
    private final List<String> features;

    /**
     * Creates the value.
     *
     * @param sourceLang source code
     * @param targetLang target code
     * @param features {@code supports_politeness}, {@code supports_glossary}, {@code supports_fused_translation}
     */
    public FeatureSupport(String sourceLang, String targetLang, List<String> features) {
        this.sourceLang = sourceLang;
        this.targetLang = targetLang;
        this.features = features == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(features));
    }

    /** @return source code */
    public String getSourceLang() {
        return sourceLang;
    }

    /** @return target code */
    public String getTargetLang() {
        return targetLang;
    }

    /** @return {@code supports_politeness}, {@code supports_glossary}, {@code supports_fused_translation} */
    public List<String> getFeatures() {
        return features;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof FeatureSupport)) {
            return false;
        }
        FeatureSupport other = (FeatureSupport) o;
        return Objects.equals(sourceLang, other.sourceLang)
                && Objects.equals(targetLang, other.targetLang)
                && Objects.equals(features, other.features);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sourceLang, targetLang, features);
    }

    @Override
    public String toString() {
        return "FeatureSupport{" + "sourceLang=" + sourceLang + ", " + "targetLang=" + targetLang + ", " + "features=" + features + "}";
    }
}
