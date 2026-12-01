package com.supertext.sdk.v2;

import com.supertext.sdk.JdkHttpTransport;
import com.supertext.sdk.Transport;
import com.supertext.sdk.v1.ApiKeyCheck;
import com.supertext.sdk.v1.HtmlDocument;
import com.supertext.sdk.v1.Politeness;
import com.supertext.sdk.v1.Segment;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Client for the Supertext API v2 (https://api-platform.supertext.com/v1, workspace keys sent as
 * {@code Bearer st_live_…}): text translation in one request, AI file translation, language detection,
 * human review ("fused"), quotes, the account and webhooks. Thread-safe; build one per key.
 */
public final class SupertextClient {

    /** The live API. */
    public static final String LIVE_BASE_URL = "https://api-platform.supertext.com/v1/";

    /** Characters per {@code POST translate/ai/text}: the API's limit. */
    public static final int DEFAULT_MAX_TEXT_CHARACTERS = 10_000;

    private static final int DEFAULT_MAX_FILE_CHARACTERS = 900_000;
    private static final Pattern BEARER = Pattern.compile("^bearer(?:[ \\t\\n\\r\\f]+|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILENAME_STAR = Pattern.compile("filename\\*\\s*=\\s*UTF-8''([^;]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILENAME_PLAIN = Pattern.compile("filename\\s*=\\s*(?:\"([^\"]*)\"|([^;\\s]+))", Pattern.CASE_INSENSITIVE);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, String> TYPES = new LinkedHashMap<>();

    static {
        TYPES.put("html", "text/html");
        TYPES.put("htm", "text/html");
        TYPES.put("txt", "text/plain");
        TYPES.put("srt", "application/x-subrip");
        TYPES.put("pdf", "application/pdf");
        TYPES.put("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        TYPES.put("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation");
        TYPES.put("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    }

    /** How the client waits (tests replace it). */
    @FunctionalInterface
    public interface Sleeper {
        /**
         * Waits.
         *
         * @param duration how long
         * @throws InterruptedException when interrupted
         */
        void sleep(Duration duration) throws InterruptedException;
    }

    /** How inline markup in texts is handled. */
    public enum TagHandling {
        /** Plain text. */
        NONE,
        /** XML, parsed strictly. */
        XML,
        /** HTML, malformed markup tolerated. */
        HTML
    }

    private final String apiKey;
    private final String baseUrl;
    private final Duration pollInterval;
    private final Duration timeout;
    private final Duration requestTimeout;
    private final int maxRetries;
    private final String userAgent;
    private final Transport transport;
    private final Sleeper sleeper;
    private final LongSupplier nanoTime;
    private final Clock wallClock;

    private SupertextClient(Builder b) {
        this.apiKey = b.apiKey == null ? "" : b.apiKey;
        String base = b.baseUrl == null || b.baseUrl.trim().isEmpty() ? LIVE_BASE_URL : b.baseUrl.trim();
        this.baseUrl = base.endsWith("/") ? base : base + "/";
        this.pollInterval = b.pollInterval;
        this.timeout = b.timeout;
        this.requestTimeout = b.requestTimeout;
        this.maxRetries = b.maxRetries;
        String agent = "supertext-sdk-java";
        this.userAgent = b.userAgent == null || b.userAgent.trim().isEmpty() ? agent : agent + " " + b.userAgent.trim();
        this.transport = b.transport != null ? b.transport : new JdkHttpTransport();
        this.sleeper = b.sleeper != null ? b.sleeper : d -> Thread.sleep(d.toMillis());
        this.nanoTime = b.nanoTime != null ? b.nanoTime : System::nanoTime;
        this.wallClock = b.wallClock != null ? b.wallClock : Clock.systemUTC();
    }

    /**
     * A builder; a blank key doesn't throw here: the first request throws {@code missing_api_key}.
     *
     * @param apiKey the key as pasted (a leading {@code Bearer } is stripped)
     * @return the builder
     */
    public static Builder builder(String apiKey) {
        return new Builder(apiKey);
    }

    @Override
    public String toString() {
        return "SupertextClient{baseUrl=" + baseUrl + "}";
    }

    // ---- protocol helpers

    /**
     * {@code Bearer <key>} for a key as pasted (spec/v2/auth-header.json).
     *
     * @param apiKey the key
     * @return the header value
     * @throws SupertextException {@code missing_api_key} for a blank key
     */
    public static String authHeader(String apiKey) {
        String key = trimAscii(BEARER.matcher(trimAscii(apiKey == null ? "" : apiKey)).replaceFirst(""));
        if (key.isEmpty()) {
            throw new SupertextException(ErrorCode.MISSING_API_KEY);
        }
        return "Bearer " + key;
    }

    /**
     * SHA-256 (lower-case hex) of the key as {@link #authHeader(String)} sends it; {@code ""} for a blank key.
     *
     * @param apiKey the key
     * @return the fingerprint
     */
    public static String fingerprint(String apiKey) {
        String key;
        try {
            key = authHeader(apiKey).substring("Bearer ".length());
        } catch (SupertextException e) {
            return "";
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte x : hash) {
                hex.append(Character.forDigit((x >> 4) & 0xf, 16)).append(Character.forDigit(x & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * Splits segments into requests (spec/v2/batching.json).
     *
     * @param segments      key → segment, in order
     * @param maxCharacters characters per text request
     * @return the requests
     */
    public static List<PlannedRequest> planRequests(Map<String, Segment> segments, int maxCharacters) {
        Map<String, Integer> plain = new LinkedHashMap<>();
        Map<String, Integer> html = new LinkedHashMap<>();
        List<String> oversized = new ArrayList<>();
        Map<String, Segment> big = new LinkedHashMap<>();
        for (Map.Entry<String, Segment> e : segments.entrySet()) {
            String text = e.getValue().getText();
            if (isBlank(text)) {
                continue;
            }
            int length = text.codePointCount(0, text.length());
            if (length > maxCharacters) {
                oversized.add(e.getKey());
                big.put(e.getKey(), e.getValue());
            } else if (e.getValue().isHtml()) {
                html.put(e.getKey(), length);
            } else {
                plain.put(e.getKey(), length);
            }
        }
        List<PlannedRequest> out = new ArrayList<>();
        split("text", plain, maxCharacters, out);
        split("html", html, maxCharacters, out);
        List<String> current = new ArrayList<>();
        long size = 0;
        for (String key : oversized) {
            String content = HtmlDocument.content(big.get(key));
            long length = content.codePointCount(0, content.length());
            if (!current.isEmpty() && size + length > DEFAULT_MAX_FILE_CHARACTERS) {
                out.add(new PlannedRequest("file", current));
                current = new ArrayList<>();
                size = 0;
            }
            current.add(key);
            size += length;
        }
        if (!current.isEmpty()) {
            out.add(new PlannedRequest("file", current));
        }
        return out;
    }

    private static void split(String kind, Map<String, Integer> lengths, int maxCharacters, List<PlannedRequest> out) {
        List<String> current = new ArrayList<>();
        long size = 0;
        for (Map.Entry<String, Integer> e : lengths.entrySet()) {
            if (!current.isEmpty() && size + e.getValue() > maxCharacters) {
                out.add(new PlannedRequest(kind, current));
                current = new ArrayList<>();
                size = 0;
            }
            current.add(e.getKey());
            size += e.getValue();
        }
        if (!current.isEmpty()) {
            out.add(new PlannedRequest(kind, current));
        }
    }

    /**
     * The Content-Type for a file name's extension; else {@code application/octet-stream}.
     *
     * @param fileName the file name
     * @return the type
     */
    public static String contentTypeFor(String fileName) {
        int dot = fileName == null ? -1 : fileName.lastIndexOf('.');
        String type = dot < 0 ? null : TYPES.get(fileName.substring(dot + 1).toLowerCase(Locale.ROOT));
        return type != null ? type : "application/octet-stream";
    }

    /**
     * The file name of a {@code Content-Disposition} header ({@code filename*=UTF-8''…} preferred).
     *
     * @param disposition the header, or {@code null}
     * @return the file name, or {@code null}
     */
    public static String fileNameFrom(String disposition) {
        if (disposition == null || disposition.isEmpty()) {
            return null;
        }
        Matcher star = FILENAME_STAR.matcher(disposition);
        if (star.find()) {
            try {
                return URLDecoder.decode(star.group(1).trim().replace("+", "%2B"), "UTF-8");
            } catch (UnsupportedEncodingException | IllegalArgumentException e) {
                // fall through to the plain parameter
            }
        }
        Matcher plain = FILENAME_PLAIN.matcher(disposition);
        return plain.find() ? (plain.group(1) != null ? plain.group(1) : plain.group(2)) : null;
    }

    // ---- account and features

    /**
     * The workspace and key behind the API key. Cost-free.
     *
     * @return the account
     * @throws InterruptedException when interrupted
     */
    public Account getAccount() throws InterruptedException {
        Map<?, ?> o = json("GET", "account", null, null, null);
        return new Account(text(o, "workspace_id"), text(o, "workspace_name"), text(o, "api_key_name"), text(o, "api_key_prefix"), text(o, "api_key_expires_at"));
    }

    /**
     * The language pairs and their features, optionally filtered. Cost-free.
     *
     * @param sourceLang only this source, or {@code null}
     * @param targetLang only this target, or {@code null}
     * @return the pairs
     * @throws InterruptedException when interrupted
     */
    public List<FeatureSupport> getFeatures(String sourceLang, String targetLang) throws InterruptedException {
        List<String> query = new ArrayList<>();
        if (sourceLang != null && !sourceLang.isEmpty()) {
            query.add("source_lang=" + encode(sourceLang));
        }
        if (targetLang != null && !targetLang.isEmpty()) {
            query.add("target_lang=" + encode(targetLang));
        }
        Map<?, ?> o = json("GET", query.isEmpty() ? "features" : "features?" + String.join("&", query), null, null, null);
        List<FeatureSupport> result = new ArrayList<>();
        Object list = o.get("supported_features");
        if (list instanceof List) {
            for (Object item : (List<?>) list) {
                Map<?, ?> m = object(item);
                if (m.get("source_lang") instanceof String && m.get("target_lang") instanceof String) {
                    result.add(new FeatureSupport((String) m.get("source_lang"), (String) m.get("target_lang"), strings(m.get("features"))));
                }
            }
        }
        return result;
    }

    /**
     * All language pairs and their features.
     *
     * @return the pairs
     * @throws InterruptedException when interrupted
     */
    public List<FeatureSupport> getFeatures() throws InterruptedException {
        return getFeatures(null, null);
    }

    /**
     * Throws unless the key is accepted ({@code GET account}).
     *
     * @throws InterruptedException when interrupted
     */
    public void validateApiKey() throws InterruptedException {
        request("GET", "account", null, null, requestTimeout, null);
    }

    /**
     * The automatic key check (spec/v2/api-key-check.json). Never throws (except when interrupted).
     *
     * @return the check
     * @throws InterruptedException when interrupted
     */
    public ApiKeyCheck checkApiKey() throws InterruptedException {
        String checkedAt = ApiKeyCheck.isoSeconds(wallClock.instant());
        String fingerprint = fingerprint(apiKey);
        if (fingerprint.isEmpty()) {
            return new ApiKeyCheck(ApiKeyCheck.Status.MISSING, checkedAt, null, null, "");
        }
        try {
            Duration t = ApiKeyCheck.TIMEOUT.compareTo(requestTimeout) < 0 ? ApiKeyCheck.TIMEOUT : requestTimeout;
            Transport.Response response = request("GET", "account", null, null, t, null);
            return new ApiKeyCheck(ApiKeyCheck.Status.OK, checkedAt, response.getStatus(), null, fingerprint);
        } catch (RuntimeException e) {
            return keyCheckFromError(e, checkedAt, fingerprint);
        }
    }

    /**
     * The key check for a failed {@code GET account}.
     *
     * @param error       what was thrown
     * @param checkedAt   when
     * @param fingerprint the key's fingerprint
     * @return the check
     */
    public static ApiKeyCheck keyCheckFromError(Throwable error, String checkedAt, String fingerprint) {
        if (!(error instanceof SupertextException)) {
            return new ApiKeyCheck(ApiKeyCheck.Status.ERROR, checkedAt, null, null, fingerprint);
        }
        SupertextException e = (SupertextException) error;
        Integer http = e.getStatus();
        ApiKeyCheck.Status status;
        if (e.getCode() == ErrorCode.MISSING_API_KEY) {
            status = ApiKeyCheck.Status.MISSING;
        } else if (http != null && (http == 401 || http == 403)) {
            status = ApiKeyCheck.Status.INVALID;
        } else if (http == null || http >= 500) {
            status = ApiKeyCheck.Status.UNREACHABLE;
        } else {
            status = ApiKeyCheck.Status.ERROR;
        }
        String code = e.getApiErrorCode();
        return new ApiKeyCheck(status, checkedAt, http, code == null ? null : code.substring(0, Math.min(100, code.length())), fingerprint);
    }

    // ---- text

    /**
     * One {@code POST translate/ai/text}: the translations in input order. Codes are sent as given.
     *
     * @param texts       the texts
     * @param targetLang  target (BCP 47)
     * @param sourceLang  source, or {@code null} to detect
     * @param politeness  formal or informal address
     * @param glossary    source → target terms (at most 100), or {@code null}
     * @param tagHandling how inline markup is handled
     * @return the translations
     * @throws InterruptedException when interrupted
     */
    public TextTranslation translateText(List<String> texts, String targetLang, String sourceLang, Politeness politeness,
                                         Map<String, String> glossary, TagHandling tagHandling) throws InterruptedException {
        Map<?, ?> o = json("POST", "translate/ai/text", jsonBytes(textPayload(texts, targetLang, sourceLang, politeness, glossary, tagHandling)), "application/json", null);
        List<String> translations = strings(o.get("translated_text"));
        if (!(o.get("translated_text") instanceof List) || translations.size() != texts.size()) {
            throw new SupertextException(ErrorCode.INCOMPLETE_RESPONSE, null, "expected " + texts.size() + " translations", null, null, null, null);
        }
        return new TextTranslation(translations, textOrNull(o, "detected_source_lang"), stringMap(o.get("enforced_terms")), textOrNull(o, "request_id"));
    }

    /**
     * What {@link #translateText} would cost (a free dry run).
     *
     * @param texts       the texts
     * @param targetLang  target
     * @param sourceLang  source, or {@code null}
     * @param politeness  formal or informal address
     * @param glossary    glossary, or {@code null}
     * @param tagHandling how inline markup is handled
     * @return the quote
     * @throws InterruptedException when interrupted
     */
    public Quote quoteText(List<String> texts, String targetLang, String sourceLang, Politeness politeness,
                           Map<String, String> glossary, TagHandling tagHandling) throws InterruptedException {
        return quote(json("POST", "translate/ai/text/quote", jsonBytes(textPayload(texts, targetLang, sourceLang, politeness, glossary, tagHandling)), "application/json", null));
    }

    /**
     * Translates keyed texts (spec/v2/batching.json): the same keys in input order, blanks unchanged.
     *
     * @param segments   key → segment, in order
     * @param targetLang target
     * @return key → translation
     * @throws InterruptedException when interrupted
     */
    public Map<String, String> translateTexts(Map<String, Segment> segments, String targetLang) throws InterruptedException {
        return translateTexts(segments, targetLang, null, Politeness.DEFAULT, null, DEFAULT_MAX_TEXT_CHARACTERS);
    }

    /**
     * Translates keyed texts (spec/v2/batching.json): the same keys in input order, blanks unchanged. Up to
     * {@code maxCharacters} per request; a longer segment goes through an HTML file.
     *
     * @param segments      key → segment, in order
     * @param targetLang    target
     * @param sourceLang    source, or {@code null}
     * @param politeness    formal or informal address
     * @param glossary      glossary, or {@code null}
     * @param maxCharacters characters per text request
     * @return key → translation
     * @throws InterruptedException when interrupted
     */
    public Map<String, String> translateTexts(Map<String, Segment> segments, String targetLang, String sourceLang, Politeness politeness,
                                              Map<String, String> glossary, int maxCharacters) throws InterruptedException {
        required(targetLang);
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, Segment> e : segments.entrySet()) {
            result.put(e.getKey(), e.getValue().getText());
        }
        for (PlannedRequest planned : planRequests(segments, maxCharacters)) {
            List<Segment> batch = new ArrayList<>();
            for (String key : planned.getKeys()) {
                batch.add(segments.get(key));
            }
            if (planned.getKind().equals("file")) {
                List<String> parsed = HtmlDocument.parse(translateHtml(HtmlDocument.build(batch), targetLang, sourceLang, politeness, glossary), batch);
                List<String> missing = new ArrayList<>();
                for (int i = 0; i < batch.size(); i++) {
                    if (parsed.get(i) == null) {
                        missing.add(planned.getKeys().get(i));
                    } else {
                        result.put(planned.getKeys().get(i), parsed.get(i));
                    }
                }
                if (!missing.isEmpty()) {
                    throw new SupertextException(ErrorCode.INCOMPLETE_RESPONSE, null, "missing: " + String.join(", ", missing), null, null, null, null);
                }
            } else {
                List<String> texts = new ArrayList<>();
                for (Segment s : batch) {
                    texts.add(s.getText());
                }
                TextTranslation answer = translateText(texts, targetLang, sourceLang, politeness, glossary,
                        planned.getKind().equals("html") ? TagHandling.HTML : TagHandling.NONE);
                for (int i = 0; i < batch.size(); i++) {
                    result.put(planned.getKeys().get(i), answer.getTranslations().get(i));
                }
            }
        }
        return Collections.unmodifiableMap(result);
    }

    // ---- AI file translation

    /**
     * Uploads a document for AI translation; returns the file id.
     *
     * @param content    the document
     * @param fileName   its name (the extension sets the Content-Type)
     * @param targetLang target
     * @param sourceLang source, or {@code null}
     * @param politeness formal or informal address
     * @param glossary   glossary, or {@code null}
     * @param useOcr     read a PDF with OCR; {@code null} to leave it out
     * @return the file id
     * @throws InterruptedException when interrupted
     */
    public String submitFile(byte[] content, String fileName, String targetLang, String sourceLang, Politeness politeness,
                             Map<String, String> glossary, Boolean useOcr) throws InterruptedException {
        Multipart form = fileForm(content, fileName, targetLang, sourceLang, politeness, glossary, useOcr);
        String fileId = textOrNull(json("POST", "translate/ai/file", form.body, form.contentType, null), "file_id");
        if (fileId == null) {
            throw new SupertextException(ErrorCode.INCOMPLETE_RESPONSE, null, "no file_id", null, null, null, null);
        }
        return fileId;
    }

    /**
     * The status of an AI file translation.
     *
     * @param fileId the file id
     * @return the status
     * @throws InterruptedException when interrupted
     */
    public FileStatus getFileStatus(String fileId) throws InterruptedException {
        Map<?, ?> o = json("GET", filePath(fileId) + "/status", null, null, null);
        return new FileStatus(text(o, "status"), textOrNull(o, "error"), intOrNull(o.get("estimated_duration_left_in_seconds")), textOrNull(o, "detected_source_lang"));
    }

    /**
     * Polls until {@code done}; throws {@code translation_error}, {@code file_deleted} or {@code timeout}.
     *
     * @param fileId the file id
     * @return the final status
     * @throws InterruptedException when interrupted
     */
    public FileStatus waitForFile(String fileId) throws InterruptedException {
        long started = nanoTime.getAsLong();
        while (true) {
            FileStatus status = getFileStatus(fileId);
            if (status.getStatus().equals("done")) {
                return status;
            }
            SupertextException error = SupertextException.forStatusValue("file", status.getStatus(), status.getError());
            if (error != null) {
                throw error;
            }
            if (Duration.ofNanos(nanoTime.getAsLong() - started).plus(pollInterval).compareTo(timeout) > 0) {
                throw new SupertextException(ErrorCode.TIMEOUT);
            }
            sleeper.sleep(pollInterval);
        }
    }

    /**
     * The translated document, or {@code null} while it isn't ready (HTTP 202).
     *
     * @param fileId the file id
     * @return the document, or {@code null}
     * @throws InterruptedException when interrupted
     */
    public DownloadedFile downloadFile(String fileId) throws InterruptedException {
        return download(request("GET", filePath(fileId) + "/translation", null, null, requestTimeout, null));
    }

    /**
     * Deletes the document and its translation. Never throws (except when interrupted).
     *
     * @param fileId the file id
     * @throws InterruptedException when interrupted
     */
    public void deleteFile(String fileId) throws InterruptedException {
        try {
            request("DELETE", filePath(fileId), null, null, requestTimeout, null);
        } catch (SupertextException e) {
            // Best effort: files expire after 24 hours anyway.
        }
    }

    /**
     * Upload, wait, download, and always delete.
     *
     * @param content    the document
     * @param fileName   its name
     * @param targetLang target
     * @param sourceLang source, or {@code null}
     * @param politeness formal or informal address
     * @param glossary   glossary, or {@code null}
     * @param useOcr     OCR for PDFs, or {@code null}
     * @return the translated document
     * @throws InterruptedException when interrupted
     */
    public DownloadedFile translateFile(byte[] content, String fileName, String targetLang, String sourceLang, Politeness politeness,
                                       Map<String, String> glossary, Boolean useOcr) throws InterruptedException {
        String fileId = submitFile(content, fileName, targetLang, sourceLang, politeness, glossary, useOcr);
        try {
            waitForFile(fileId);
            DownloadedFile file = downloadFile(fileId);
            if (file == null || file.getContent().length == 0) {
                throw new SupertextException(ErrorCode.INCOMPLETE_RESPONSE, null, "empty document", null, null, null, null);
            }
            return file;
        } finally {
            deleteFile(fileId);
        }
    }

    /**
     * One HTML document through the file endpoint (as {@code content.html}).
     *
     * @param html       the document
     * @param targetLang target
     * @param sourceLang source, or {@code null}
     * @param politeness formal or informal address
     * @param glossary   glossary, or {@code null}
     * @return the translated document
     * @throws InterruptedException when interrupted
     */
    public String translateHtml(String html, String targetLang, String sourceLang, Politeness politeness, Map<String, String> glossary)
            throws InterruptedException {
        return new String(translateFile(html.getBytes(StandardCharsets.UTF_8), "content.html", targetLang, sourceLang, politeness, glossary, null).getContent(),
                StandardCharsets.UTF_8);
    }

    /**
     * What translating a document would cost.
     *
     * @param content    the document
     * @param fileName   its name
     * @param targetLang target
     * @param sourceLang source, or {@code null}
     * @param politeness formal or informal address
     * @param glossary   glossary, or {@code null}
     * @param useOcr     OCR for PDFs, or {@code null}
     * @return the quote
     * @throws InterruptedException when interrupted
     */
    public Quote quoteFile(byte[] content, String fileName, String targetLang, String sourceLang, Politeness politeness,
                           Map<String, String> glossary, Boolean useOcr) throws InterruptedException {
        Multipart form = fileForm(content, fileName, targetLang, sourceLang, politeness, glossary, useOcr);
        return quote(json("POST", "translate/ai/file/quote", form.body, form.contentType, null));
    }

    // ---- language detection

    /**
     * The language of a text (the first 500 characters are read). Empty when none was found.
     *
     * @param text the text
     * @return what was found
     * @throws InterruptedException when interrupted
     */
    public List<DetectedLanguage> detectLanguage(String text) throws InterruptedException {
        return detected(json("POST", "detect-languages/text", jsonBytes(Collections.singletonMap("text", text)), "application/json", null));
    }

    /**
     * What a detection would cost.
     *
     * @param text the text
     * @return the quote
     * @throws InterruptedException when interrupted
     */
    public Quote quoteDetection(String text) throws InterruptedException {
        return quote(json("POST", "detect-languages/text/quote", jsonBytes(Collections.singletonMap("text", text)), "application/json", null));
    }

    /**
     * The language of a document.
     *
     * @param content  the document
     * @param fileName its name
     * @return what was found
     * @throws InterruptedException when interrupted
     */
    public List<DetectedLanguage> detectFileLanguage(byte[] content, String fileName) throws InterruptedException {
        Multipart form = multipart(Collections.emptyList(), content, fileName);
        return detected(json("POST", "detect-languages/file", form.body, form.contentType, null));
    }

    /**
     * What detecting a document's language would cost.
     *
     * @param content  the document
     * @param fileName its name
     * @return the quote
     * @throws InterruptedException when interrupted
     */
    public Quote quoteFileDetection(byte[] content, String fileName) throws InterruptedException {
        Multipart form = multipart(Collections.emptyList(), content, fileName);
        return quote(json("POST", "detect-languages/file/quote", form.body, form.contentType, null));
    }

    // ---- human review ("fused")

    /**
     * Orders a reviewed translation of a text; the source language is required. Charged when accepted.
     *
     * @param text           the text
     * @param sourceLang     source
     * @param targetLang     target
     * @param politeness     formal or informal address
     * @param briefing       instructions for the reviewer (orders Optimisation), or {@code null}
     * @param idempotencyKey sent as {@code Idempotency-Key}, or {@code null}
     * @return the order
     * @throws InterruptedException when interrupted
     */
    public FusedOrder orderFusedText(String text, String sourceLang, String targetLang, Politeness politeness, String briefing, String idempotencyKey)
            throws InterruptedException {
        Map<String, String> extra = idempotencyKey == null || idempotencyKey.isEmpty() ? null : Collections.singletonMap("Idempotency-Key", idempotencyKey);
        return fusedOrder(json("POST", "translate/fused/text", jsonBytes(fusedPayload(text, sourceLang, targetLang, politeness, briefing)), "application/json", extra));
    }

    /**
     * The status of a human-review text order.
     *
     * @param translationId the order id
     * @return the status
     * @throws InterruptedException when interrupted
     */
    public FusedStatus getFusedTextStatus(String translationId) throws InterruptedException {
        return fusedStatus(json("GET", "translate/fused/text/" + encode(translationId) + "/status", null, null, null));
    }

    /**
     * The reviewed text, or {@code null} while it isn't delivered yet (HTTP 202).
     *
     * @param translationId the order id
     * @return the text, or {@code null}
     * @throws InterruptedException when interrupted
     */
    public String getFusedText(String translationId) throws InterruptedException {
        Transport.Response response = request("GET", "translate/fused/text/" + encode(translationId) + "/translation", null, null, requestTimeout, null);
        if (response.getStatus() == 202) {
            return null;
        }
        Object value = parseObject(response.getBody()).get("translated_text");
        if (!(value instanceof String)) {
            throw new SupertextException(ErrorCode.INCOMPLETE_RESPONSE, null, "no translated_text", null, null, null, null);
        }
        return (String) value;
    }

    /**
     * What a human-review text order would cost and how long it would take.
     *
     * @param text       the text
     * @param sourceLang source
     * @param targetLang target
     * @param politeness formal or informal address
     * @param briefing   briefing, or {@code null}
     * @return the quote
     * @throws InterruptedException when interrupted
     */
    public FusedQuote quoteFusedText(String text, String sourceLang, String targetLang, Politeness politeness, String briefing) throws InterruptedException {
        return fusedQuote(json("POST", "translate/fused/text/quote", jsonBytes(fusedPayload(text, sourceLang, targetLang, politeness, briefing)), "application/json", null));
    }

    /**
     * Orders a reviewed translation of a document; it comes back in its own format (HTML as HTML), a PDF as DOCX.
     *
     * @param content    the document
     * @param fileName   its name
     * @param sourceLang source
     * @param targetLang target
     * @param politeness formal or informal address
     * @param briefing   briefing, or {@code null}
     * @param useOcr     OCR for PDFs, or {@code null}
     * @return the order
     * @throws InterruptedException when interrupted
     */
    public FusedOrder orderFusedFile(byte[] content, String fileName, String sourceLang, String targetLang, Politeness politeness, String briefing, Boolean useOcr)
            throws InterruptedException {
        Multipart form = fusedForm(content, fileName, sourceLang, targetLang, politeness, briefing, useOcr);
        return fusedOrder(json("POST", "translate/fused/file", form.body, form.contentType, null));
    }

    /**
     * The status of a human-review document order.
     *
     * @param translationId the order id
     * @return the status
     * @throws InterruptedException when interrupted
     */
    public FusedStatus getFusedFileStatus(String translationId) throws InterruptedException {
        return fusedStatus(json("GET", "translate/fused/file/" + encode(translationId) + "/status", null, null, null));
    }

    /**
     * The reviewed document, or {@code null} until a reviewer delivers (HTTP 202).
     *
     * @param translationId the order id
     * @return the document, or {@code null}
     * @throws InterruptedException when interrupted
     */
    public DownloadedFile downloadFusedFile(String translationId) throws InterruptedException {
        return download(request("GET", "translate/fused/file/" + encode(translationId) + "/translation", null, null, requestTimeout, null));
    }

    /**
     * What a human-review document order would cost and how long it would take.
     *
     * @param content    the document
     * @param fileName   its name
     * @param sourceLang source
     * @param targetLang target
     * @param politeness formal or informal address
     * @param briefing   briefing, or {@code null}
     * @param useOcr     OCR for PDFs, or {@code null}
     * @return the quote
     * @throws InterruptedException when interrupted
     */
    public FusedQuote quoteFusedFile(byte[] content, String fileName, String sourceLang, String targetLang, Politeness politeness, String briefing, Boolean useOcr)
            throws InterruptedException {
        Multipart form = fusedForm(content, fileName, sourceLang, targetLang, politeness, briefing, useOcr);
        return fusedQuote(json("POST", "translate/fused/file/quote", form.body, form.contentType, null));
    }

    // ---- webhooks

    /**
     * This key's webhooks.
     *
     * @return the webhooks
     * @throws InterruptedException when interrupted
     */
    public List<Webhook> listWebhooks() throws InterruptedException {
        Object items = json("GET", "webhooks", null, null, null).get("items");
        List<Webhook> result = new ArrayList<>();
        if (items instanceof List) {
            for (Object item : (List<?>) items) {
                result.add(webhook(object(item), false));
            }
        }
        return result;
    }

    /**
     * Registers a webhook; the result's secret is shown only once: store it.
     *
     * @param url         where events go ({@code https})
     * @param eventTypes  the event types
     * @param description a note, or {@code null}
     * @return the webhook with its secret
     * @throws InterruptedException when interrupted
     */
    public Webhook createWebhook(String url, List<String> eventTypes, String description) throws InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("url", url);
        body.put("event_types", eventTypes);
        if (description != null) {
            body.put("description", description);
        }
        return webhook(json("POST", "webhooks", jsonBytes(body), "application/json", null), true);
    }

    /**
     * One webhook.
     *
     * @param webhookId the id
     * @return the webhook
     * @throws InterruptedException when interrupted
     */
    public Webhook getWebhook(String webhookId) throws InterruptedException {
        return webhook(json("GET", "webhooks/" + encode(webhookId), null, null, null), false);
    }

    /**
     * Changes only the fields given ({@code null}: unchanged).
     *
     * @param webhookId        the id
     * @param url              new URL, or {@code null}
     * @param eventTypes       new event types, or {@code null}
     * @param description      new note, or {@code null}
     * @param enabled          {@code true} switches a disabled webhook back on, or {@code null}
     * @param clearDescription sends description null
     * @return the webhook
     * @throws InterruptedException when interrupted
     */
    public Webhook updateWebhook(String webhookId, String url, List<String> eventTypes, String description, Boolean enabled, boolean clearDescription)
            throws InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        if (url != null) {
            body.put("url", url);
        }
        if (eventTypes != null) {
            body.put("event_types", eventTypes);
        }
        if (description != null || clearDescription) {
            body.put("description", description);
        }
        if (enabled != null) {
            body.put("enabled", enabled);
        }
        return webhook(json("PATCH", "webhooks/" + encode(webhookId), jsonBytes(body), "application/json", null), false);
    }

    /**
     * Deletes a webhook.
     *
     * @param webhookId the id
     * @throws InterruptedException when interrupted
     */
    public void deleteWebhook(String webhookId) throws InterruptedException {
        request("DELETE", "webhooks/" + encode(webhookId), null, null, requestTimeout, null);
    }

    /**
     * Sends a test event (at most one per 5 seconds).
     *
     * @param webhookId the id
     * @return what happened
     * @throws InterruptedException when interrupted
     */
    public WebhookTestResult testWebhook(String webhookId) throws InterruptedException {
        Map<?, ?> o = json("POST", "webhooks/" + encode(webhookId) + "/test", null, null, null);
        Integer duration = intOrNull(o.get("duration_ms"));
        return new WebhookTestResult(Boolean.TRUE.equals(o.get("delivered")), intOrNull(o.get("status_code")), textOrNull(o, "error"), duration == null ? 0 : duration);
    }

    // ---- HTTP

    private Map<?, ?> json(String method, String path, byte[] body, String contentType, Map<String, String> extra) throws InterruptedException {
        return parseObject(request(method, path, body, contentType, requestTimeout, extra).getBody());
    }

    private Transport.Response request(String method, String path, byte[] body, String contentType, Duration requestTimeout,
                                       Map<String, String> extra) throws InterruptedException {
        String authorization = authHeader(apiKey);
        String key = authorization.substring("Bearer ".length());
        Map<String, String> headers = new LinkedHashMap<>();
        if (extra != null) {
            headers.putAll(extra);
        }
        headers.put("Authorization", authorization);
        headers.put("Accept", "application/json, application/problem+json");
        headers.put("User-Agent", userAgent);
        if (contentType != null) {
            headers.put("Content-Type", contentType);
        }
        Transport.Request request = new Transport.Request(method, URI.create(baseUrl + path), headers, body, requestTimeout);
        for (int attempt = 0; ; attempt++) {
            Transport.Response response;
            try {
                response = transport.send(request);
            } catch (IOException e) {
                String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                String detail = message.replace(key, "***");
                throw new SupertextException(ErrorCode.TRANSPORT_ERROR, null, detail, null, null, null, detail.equals(message) ? e : null);
            }
            int status = response.getStatus();
            if (status >= 200 && status < 300) {
                return response;
            }
            if (status == 429 && attempt < maxRetries) {
                sleeper.sleep(Duration.ofMillis(com.supertext.sdk.v1.SupertextClient.retryDelayMs(attempt, response.getHeader("Retry-After"))));
                continue;
            }
            throw SupertextException.forResponse(status, response.getBody().replace(key, "***"));
        }
    }

    // ---- payloads

    private static final class Multipart {
        final byte[] body;
        final String contentType;

        Multipart(byte[] body, String contentType) {
            this.body = body;
            this.contentType = contentType;
        }
    }

    private static String required(String code) {
        String value = trimAscii(code == null ? "" : code);
        if (value.isEmpty()) {
            throw new SupertextException(ErrorCode.UNSUPPORTED_LANGUAGE);
        }
        return value;
    }

    private static String politeness(Politeness politeness) {
        return politeness == Politeness.MORE ? "more" : politeness == Politeness.LESS ? "less" : null;
    }

    private static Map<String, Object> textPayload(List<String> texts, String targetLang, String sourceLang, Politeness politeness,
                                                   Map<String, String> glossary, TagHandling tagHandling) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("text", new ArrayList<>(texts));
        body.put("target_lang", required(targetLang));
        String source = trimAscii(sourceLang == null ? "" : sourceLang);
        if (!source.isEmpty()) {
            body.put("source_lang", source);
        }
        if (politeness(politeness) != null) {
            body.put("politeness", politeness(politeness));
        }
        if (glossary != null && !glossary.isEmpty()) {
            body.put("glossary", new LinkedHashMap<>(glossary));
        }
        if (tagHandling == TagHandling.HTML) {
            body.put("tag_handling", "html");
        } else if (tagHandling == TagHandling.XML) {
            body.put("tag_handling", "xml");
        }
        return body;
    }

    private static Multipart fileForm(byte[] content, String fileName, String targetLang, String sourceLang, Politeness politeness,
                                      Map<String, String> glossary, Boolean useOcr) {
        List<String[]> fields = new ArrayList<>();
        fields.add(new String[] {"target_lang", required(targetLang)});
        String source = trimAscii(sourceLang == null ? "" : sourceLang);
        if (!source.isEmpty()) {
            fields.add(new String[] {"source_lang", source});
        }
        if (politeness(politeness) != null) {
            fields.add(new String[] {"politeness", politeness(politeness)});
        }
        if (glossary != null && !glossary.isEmpty()) {
            fields.add(new String[] {"glossary", Json.write(new LinkedHashMap<>(glossary))});
        }
        if (useOcr != null) {
            fields.add(new String[] {"use_ocr", useOcr ? "true" : "false"});
        }
        return multipart(fields, content, fileName);
    }

    private static Map<String, Object> fusedPayload(String text, String sourceLang, String targetLang, Politeness politeness, String briefing) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("text", text);
        body.put("source_lang", required(sourceLang));
        body.put("target_lang", required(targetLang));
        if (politeness(politeness) != null) {
            body.put("politeness", politeness(politeness));
        }
        if (briefing != null && !briefing.isEmpty()) {
            body.put("briefing", briefing);
        }
        return body;
    }

    private static Multipart fusedForm(byte[] content, String fileName, String sourceLang, String targetLang, Politeness politeness, String briefing, Boolean useOcr) {
        List<String[]> fields = new ArrayList<>();
        fields.add(new String[] {"target_lang", required(targetLang)});
        fields.add(new String[] {"source_lang", required(sourceLang)});
        if (politeness(politeness) != null) {
            fields.add(new String[] {"politeness", politeness(politeness)});
        }
        if (briefing != null && !briefing.isEmpty()) {
            fields.add(new String[] {"briefing", briefing});
        }
        if (useOcr != null) {
            fields.add(new String[] {"use_ocr", useOcr ? "true" : "false"});
        }
        return multipart(fields, content, fileName);
    }

    private static byte[] jsonBytes(Object value) {
        return Json.write(value).getBytes(StandardCharsets.UTF_8);
    }

    private static Multipart multipart(List<String[]> fields, byte[] content, String fileName) {
        byte[] random = new byte[12];
        RANDOM.nextBytes(random);
        StringBuilder hex = new StringBuilder();
        for (byte x : random) {
            hex.append(Character.forDigit((x >> 4) & 0xf, 16)).append(Character.forDigit(x & 0xf, 16));
        }
        String boundary = "----supertext-" + hex;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StringBuilder head = new StringBuilder();
        for (String[] field : fields) {
            head.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"").append(field[0]).append("\"\r\n\r\n")
                    .append(field[1]).append("\r\n");
        }
        String name = fileName == null ? "file" : fileName.replaceAll("[\"\\r\\n\\\\]", "_");
        head.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"file\"; filename=\"").append(name)
                .append("\"\r\nContent-Type: ").append(contentTypeFor(fileName)).append("\r\n\r\n");
        byte[] headBytes = head.toString().getBytes(StandardCharsets.UTF_8);
        out.write(headBytes, 0, headBytes.length);
        byte[] data = content == null ? new byte[0] : content;
        out.write(data, 0, data.length);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        out.write(tail, 0, tail.length);
        return new Multipart(out.toByteArray(), "multipart/form-data; boundary=" + boundary);
    }

    // ---- answers

    private static Map<?, ?> parseObject(String body) {
        try {
            return object(Json.parse(body));
        } catch (IllegalArgumentException e) {
            return Collections.emptyMap();
        }
    }

    private static Map<?, ?> object(Object value) {
        return value instanceof Map ? (Map<?, ?>) value : Collections.emptyMap();
    }

    private static String text(Map<?, ?> o, String name) {
        Object v = o.get(name);
        return v instanceof String ? (String) v : "";
    }

    private static String textOrNull(Map<?, ?> o, String name) {
        Object v = o.get(name);
        return v instanceof String && !((String) v).isEmpty() ? (String) v : null;
    }

    private static Integer intOrNull(Object v) {
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            if (d == Math.rint(d) && Math.abs(d) <= Integer.MAX_VALUE) {
                return (int) d;
            }
        }
        return null;
    }

    private static List<String> strings(Object v) {
        List<String> out = new ArrayList<>();
        if (v instanceof List) {
            for (Object item : (List<?>) v) {
                if (item instanceof String) {
                    out.add((String) item);
                }
            }
        }
        return out;
    }

    private static Map<String, String> stringMap(Object v) {
        if (!(v instanceof Map)) {
            return null;
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
            if (e.getValue() instanceof String) {
                out.put(String.valueOf(e.getKey()), (String) e.getValue());
            }
        }
        return out;
    }

    private static Map<String, Double> prices(Object v) {
        Map<String, Double> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : object(v).entrySet()) {
            if (e.getValue() instanceof Number) {
                out.put(String.valueOf(e.getKey()), ((Number) e.getValue()).doubleValue());
            }
        }
        return out;
    }

    private static Quote quote(Map<?, ?> o) {
        Integer count = intOrNull(o.get("character_count"));
        return new Quote(count == null ? 0 : count, prices(o.get("prices")));
    }

    private static List<DetectedLanguage> detected(Map<?, ?> o) {
        List<DetectedLanguage> out = new ArrayList<>();
        Object list = o.get("detected_languages");
        if (list instanceof List) {
            for (Object item : (List<?>) list) {
                Map<?, ?> d = object(item);
                if (d.get("lang_code") instanceof String) {
                    Object c = d.get("confidence");
                    out.add(new DetectedLanguage((String) d.get("lang_code"), c instanceof Number ? ((Number) c).doubleValue() : null,
                            Boolean.TRUE.equals(d.get("supports_translation"))));
                }
            }
        }
        return out;
    }

    private static FusedOrder fusedOrder(Map<?, ?> o) {
        String id = textOrNull(o, "translation_id");
        if (id == null) {
            throw new SupertextException(ErrorCode.INCOMPLETE_RESPONSE, null, "no translation_id", null, null, null, null);
        }
        return new FusedOrder(id, Boolean.TRUE.equals(o.get("briefing_applied")), text(o, "service_label"), textOrNull(o, "request_id"));
    }

    private static FusedStatus fusedStatus(Map<?, ?> o) {
        Integer left = intOrNull(o.get("estimated_duration_left_in_seconds"));
        return new FusedStatus(text(o, "status"), textOrNull(o, "detected_source_lang"), left == null ? 0 : left, textOrNull(o, "error"));
    }

    private static FusedQuote fusedQuote(Map<?, ?> o) {
        Integer duration = intOrNull(o.get("estimated_duration_in_seconds"));
        Integer words = intOrNull(o.get("word_count"));
        return new FusedQuote(prices(o.get("prices")), duration == null ? 0 : duration, words == null ? 0 : words, intOrNull(o.get("character_count")),
                Boolean.TRUE.equals(o.get("briefing_applied")), text(o, "service_label"));
    }

    private static Webhook webhook(Map<?, ?> o, boolean withSecret) {
        Integer failures = intOrNull(o.get("consecutive_failures"));
        return new Webhook(text(o, "id"), text(o, "url"), strings(o.get("event_types")), textOrNull(o, "description"), text(o, "status"),
                textOrNull(o, "disabled_reason"), text(o, "created_at"), textOrNull(o, "last_delivery_at"), textOrNull(o, "last_failure_at"),
                textOrNull(o, "last_failure_reason"), failures == null ? 0 : failures, withSecret ? text(o, "secret") : null);
    }

    private static DownloadedFile download(Transport.Response response) {
        if (response.getStatus() == 202) {
            return null;
        }
        return new DownloadedFile(response.getBodyBytes(), fileNameFrom(response.getHeader("Content-Disposition")));
    }

    private static String filePath(String fileId) {
        return "translate/ai/file/" + encode(fileId);
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    static String trimAscii(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && SupertextException.isAsciiSpace(text.charAt(start))) {
            start++;
        }
        while (end > start && SupertextException.isAsciiSpace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }

    private static boolean isBlank(String text) {
        return trimAscii(text).isEmpty();
    }

    /** Builds a {@link SupertextClient}. */
    public static final class Builder {
        private final String apiKey;
        private String baseUrl = LIVE_BASE_URL;
        private Duration pollInterval = Duration.ofSeconds(2);
        private Duration timeout = Duration.ofSeconds(180);
        private Duration requestTimeout = Duration.ofSeconds(30);
        private int maxRetries = 4;
        private String userAgent;
        private Transport transport;
        private Sleeper sleeper;
        private LongSupplier nanoTime;
        private Clock wallClock;

        private Builder(String apiKey) {
            this.apiKey = apiKey;
        }

        /**
         * Sets baseUrl.
         *
         * @param baseUrl the API's base URL (default the live API)
         * @return this
         */
        public Builder baseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
            return this;
        }

        /**
         * Sets pollInterval.
         *
         * @param pollInterval wait between status polls (default 2 s)
         * @return this
         */
        public Builder pollInterval(Duration pollInterval) {
            this.pollInterval = positive(pollInterval, "pollInterval");
            return this;
        }

        /**
         * Sets timeout.
         *
         * @param timeout give up waiting for an AI file translation after this long (default 180 s)
         * @return this
         */
        public Builder timeout(Duration timeout) {
            this.timeout = positive(timeout, "timeout");
            return this;
        }

        /**
         * Sets requestTimeout.
         *
         * @param requestTimeout timeout of a single HTTP request (default 30 s)
         * @return this
         */
        public Builder requestTimeout(Duration requestTimeout) {
            this.requestTimeout = positive(requestTimeout, "requestTimeout");
            return this;
        }

        /**
         * Sets maxRetries.
         *
         * @param maxRetries retries after HTTP 429 (default 4)
         * @return this
         */
        public Builder maxRetries(int maxRetries) {
            if (maxRetries < 0) {
                throw new IllegalArgumentException("maxRetries must not be negative");
            }
            this.maxRetries = maxRetries;
            return this;
        }

        /**
         * Sets userAgent.
         *
         * @param userAgent appended to the User-Agent
         * @return this
         */
        public Builder userAgent(String userAgent) {
            this.userAgent = userAgent;
            return this;
        }

        /**
         * Sets transport.
         *
         * @param transport the HTTP layer (default the JDK's HttpClient)
         * @return this
         */
        public Builder transport(Transport transport) {
            this.transport = transport;
            return this;
        }

        /**
         * Sets sleeper.
         *
         * @param sleeper how to wait (tests)
         * @return this
         */
        public Builder sleeper(Sleeper sleeper) {
            this.sleeper = sleeper;
            return this;
        }

        /**
         * Sets nanoTime.
         *
         * @param nanoTime monotonic clock (tests)
         * @return this
         */
        public Builder nanoTime(LongSupplier nanoTime) {
            this.nanoTime = nanoTime;
            return this;
        }

        /**
         * Sets wallClock.
         *
         * @param wallClock clock for the key check's time (tests)
         * @return this
         */
        public Builder wallClock(Clock wallClock) {
            this.wallClock = wallClock;
            return this;
        }

        /** @return the client */
        public SupertextClient build() {
            return new SupertextClient(this);
        }

        private static Duration positive(Duration value, String name) {
            if (value == null || value.isNegative() || value.isZero()) {
                throw new IllegalArgumentException(name + " must be positive");
            }
            return value;
        }
    }
}
