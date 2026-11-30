package com.supertext.sdk.v2;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Verifies webhook requests the Standard Webhooks way (spec/v2/webhooks.json). */
public final class Webhooks {

    /** How far a webhook's timestamp may be from now, either way. */
    public static final long TOLERANCE_SECONDS = 300;

    private Webhooks() {
    }

    /**
     * The verified event, with the system clock.
     *
     * @param secret  the {@code whsec_…} secret from the create answer
     * @param headers the request headers (names in any case)
     * @param rawBody the body as received, before any JSON parsing
     * @return the event
     * @throws SupertextException {@link ErrorCode#INVALID_WEBHOOK}
     */
    public static WebhookEvent verify(String secret, Map<String, String> headers, String rawBody) {
        return verify(secret, headers, rawBody, Instant.now());
    }

    /**
     * The verified event.
     *
     * @param secret  the {@code whsec_…} secret from the create answer
     * @param headers the request headers (names in any case)
     * @param rawBody the body as received, before any JSON parsing
     * @param now     the current time
     * @return the event
     * @throws SupertextException {@link ErrorCode#INVALID_WEBHOOK}
     */
    public static WebhookEvent verify(String secret, Map<String, String> headers, String rawBody, Instant now) {
        String encoded = secret == null ? "" : secret.startsWith("whsec_") ? secret.substring(6) : secret;
        byte[] key;
        try {
            key = encoded.length() % 4 == 0 ? Base64.getDecoder().decode(encoded) : new byte[0];
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
        if (key.length == 0 || headers == null || rawBody == null) {
            throw invalid();
        }
        String id = header(headers, "webhook-id");
        String timestamp = header(headers, "webhook-timestamp");
        String signatures = header(headers, "webhook-signature");
        if (id == null || id.isEmpty() || timestamp == null || signatures == null || !timestamp.matches("[0-9]{1,18}")) {
            throw invalid();
        }
        if (Math.abs(now.getEpochSecond() - Long.parseLong(timestamp)) > TOLERANCE_SECONDS) {
            throw invalid();
        }
        byte[] expected;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            expected = Base64.getEncoder().encode(mac.doFinal((id + "." + timestamp + "." + rawBody).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
        boolean matched = false;
        for (String entry : signatures.split(" ")) {
            int comma = entry.indexOf(',');
            if (comma > 0 && entry.substring(0, comma).equals("v1")
                    && MessageDigest.isEqual(entry.substring(comma + 1).getBytes(StandardCharsets.US_ASCII), expected)) {
                matched = true;
            }
        }
        if (!matched) {
            throw invalid();
        }
        Object parsed;
        try {
            parsed = Json.parse(rawBody);
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
        if (!(parsed instanceof Map)) {
            throw invalid();
        }
        Map<?, ?> event = (Map<?, ?>) parsed;
        if (!(event.get("type") instanceof String) || !(event.get("timestamp") instanceof String)) {
            throw invalid();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        if (event.get("data") instanceof Map) {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) event.get("data")).entrySet()) {
                data.put(String.valueOf(e.getKey()), e.getValue());
            }
        }
        return new WebhookEvent(id, (String) event.get("type"), (String) event.get("timestamp"), Collections.unmodifiableMap(data));
    }

    private static String header(Map<String, String> headers, String name) {
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static SupertextException invalid() {
        return new SupertextException(ErrorCode.INVALID_WEBHOOK);
    }
}
