package com.isc.edrak.console;

import com.anthropic.models.messages.MessageParam;
import com.isc.edrak.console.model.ConversationModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Arabic, every word — for what was said before the switch too. Text the
 * console would show in another language is translated to Iraqi Arabic by
 * the conversation's model, once, and kept by its hash. A rendering of the
 * record, never the record: the transcript stays as it was spoken. Which
 * model renders it, and why that is not EdrakQi's choice: ADR-047.
 */
@Service
public class ConsoleTranslationService {

    private static final Logger log = LoggerFactory.getLogger(ConsoleTranslationService.class);
    // Arabic output runs to ~1.3x the English tokens: a batch must fit the answer's ceiling, or the JSON is cut and the batch lost.
    private static final int BATCH_CHARS = 6_000;
    // Labeeb's limit is 90 s a call; thirty items is what fits it comfortably (A6, 27 Sep).
    private static final int MAX_ITEMS = 30;

    private final ObjectProvider<ConversationModel> model;
    private final ObjectProvider<com.isc.edrak.ecosystem.McpDirectoryService> directory;
    private final com.isc.edrak.ecosystem.ConsultPolicy policy;
    private final ObjectProvider<com.isc.edrak.security.CallerIdentityResolver> callers;
    private final TranslationRenderer renderer;
    private final com.isc.edrak.console.translate.TranslationQueue queue;
    private final ObjectProvider<com.isc.edrak.semantic.bilingual.Translator> inBoundary;
    private final ConsoleChatProperties properties;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private OutboundChatCeiling ceiling;
    private final java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(30)).build();

    public ConsoleTranslationService(ObjectProvider<ConversationModel> model, ObjectProvider<com.isc.edrak.semantic.bilingual.Translator> inBoundary,
                                     ConsoleChatProperties properties, JdbcTemplate jdbc, ObjectMapper json, Clock clock,
                                     ObjectProvider<com.isc.edrak.ecosystem.McpDirectoryService> directory,
                                     ObjectProvider<com.isc.edrak.security.CallerIdentityResolver> callers,
                                     TranslationRenderer renderer,
                                     com.isc.edrak.console.translate.TranslationQueue queue,
                                     com.isc.edrak.ecosystem.ConsultPolicy policy) {
        this.queue = queue;
        this.policy = policy;
        this.directory = directory;
        this.callers = callers;
        this.renderer = renderer;
        this.model = model;
        this.inBoundary = inBoundary;
        this.properties = properties;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void ceiling(OutboundChatCeiling ceiling) {
        this.ceiling = ceiling;
    }

    /**
     * The words a person reads are shown to the conversation's model to be translated; under a model outside ISC, a
     * person cleared above its ceiling may be reading what does not leave ISC (F-014), and the text carries no
     * classification to tell. Nor does a rendering made for nobody in particular. Those go to ISC's own renderers only.
     */
    private boolean heldWithinIsc(com.isc.edrak.security.CallerIdentity caller) {
        var held = ceiling;
        return held != null && held.now() != null && (caller == null || held.above(caller));
    }

    /** Thrown by {@link #ask} instead of sending to a model outside ISC; the batch is rendered within ISC instead. */
    private static final class HeldWithinIsc extends RuntimeException {
        HeldWithinIsc() {
            super("held within ISC", null, false, false);
        }
    }

    /**
     * The translation call, one plain non-streaming request. On the Anthropic
     * provider it goes straight to the Messages API over HttpClient with the
     * translation model (Sonnet by default): on one organisation Opus-class
     * models sit behind a classifier that declined plain business sentences
     * ("What next?"), and a rendering must not depend on that. Other providers
     * go through the port.
     */
    private String ask(String system, String user) {
        return ask(system, user, null, callerNow());
    }

    /**
     * One plain, non-streaming request. When a person has pointed the Arabic
     * pass at an MCP that generates text — Labeeb's language endpoint, say —
     * it is asked first; anything it cannot render falls back to the
     * conversation's own model, so a rendering is never lost to a setting.
     */
    private String ask(String system, String user, String lang, com.isc.edrak.security.CallerIdentity caller) {
        var rendered = renderMcp(system, user, lang, caller);
        if (!rendered.isBlank()) {
            return rendered;
        }
        var client = model.getIfAvailable();
        if (client == null || !client.configured()) {
            return "";
        }
        if (heldWithinIsc(caller)) {
            throw new HeldWithinIsc();
        }
        if (!"anthropic".equals(client.provider()) || properties.apiKey() == null || properties.apiKey().isBlank()) {
            var message = client.complete(new ConversationModel.Request(system,
                    List.of(MessageParam.builder().role(MessageParam.Role.USER).content(user).build()), List.of(), 8_000, "low", true), e -> { });
            var text = new StringBuilder();
            message.content().forEach(b -> b.text().ifPresent(t -> text.append(t.text())));
            return text.toString();
        }
        var body = new LinkedHashMap<String, Object>();
        body.put("model", properties.translationModelOrDefault());
        body.put("max_tokens", 8_000);
        body.put("system", system);
        body.put("messages", List.of(Map.of("role", "user", "content", user)));
        body.put("thinking", Map.of("type", "disabled"));
        var base = properties.baseUrl() == null || properties.baseUrl().isBlank() ? "https://api.anthropic.com" : properties.baseUrl().replaceAll("/+$", "");
        try {
            var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + "/v1/messages"))
                    .timeout(java.time.Duration.ofMinutes(5))
                    .header("x-api-key", properties.apiKey())
                    .header("anthropic-version", "2023-06-01")
                    .header("content-type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                    .build();
            var response = http.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                // Not a decline: a decline comes back empty with a 200. Saying
                // "" here sent the batch down the halving path, one call per
                // sentence, into an endpoint that was already refusing.
                throw new ModelUnavailableException("the model endpoint answered " + response.statusCode());
            }
            var tree = json.readTree(response.body());
            if (!"end_turn".equals(tree.path("stop_reason").asString())) {
                log.warn("Translation: stop {} {}", tree.path("stop_reason").asString(), tree.path("stop_details").path("category").asString());
            }
            var text = new StringBuilder();
            for (var block : tree.path("content")) {
                if ("text".equals(block.path("type").asString())) text.append(block.path("text").asString());
            }
            return text.toString();
        } catch (java.io.IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new ModelUnavailableException("the translation request did not complete: " + e.getMessage());
        }
    }

    /**
     * The person on whose behalf a rendering is made, taken while their request
     * is still on this thread.
     *
     * <p>The queue does the rendering on its own threads, where there is no
     * request and so no identity — and the renderer needs one, because
     * consulting an MCP is audited under the person who caused it. Resolving it
     * inside the work silently failed and sent every sentence to the fallback
     * instead of to the endpoint a person had chosen. So it travels with the
     * work.
     */
    private com.isc.edrak.security.CallerIdentity callerNow() {
        var resolver = callers.getIfAvailable();
        if (resolver == null) {
            return null;
        }
        try {
            return resolver.current();
        } catch (RuntimeException noCaller) {
            return null;
        }
    }

    private String renderMcp(String system, String user, String lang, com.isc.edrak.security.CallerIdentity caller) {
        var dir = directory.getIfAvailable();
        if (dir == null || caller == null) {
            return "";
        }
        return renderer.render(dir, caller, system, user, lang).orElse("");
    }

    /** Each text translated to {@code lang}; a text that cannot be translated comes back as itself. */
    public List<String> translate(List<String> texts, String lang) {
        var out = new ArrayList<String>(texts.size());
        var missing = new LinkedHashMap<String, String>(); // hash → source
        var hashes = new ArrayList<String>();
        for (var t : texts) {
            hashes.add(t == null || t.isBlank() ? "" : hash(t));
        }
        // One read for the whole request, not one per text.
        var known = new java.util.HashMap<String, String>();
        var wanted = hashes.stream().filter(h -> !h.isEmpty()).distinct().toArray(String[]::new);
        if (wanted.length > 0) {
            for (var row : jdbc.queryForList("SELECT source_hash, translated FROM console_translation WHERE lang = ? AND source_hash = ANY(?)", lang, wanted)) {
                known.put(String.valueOf(row.get("source_hash")), String.valueOf(row.get("translated")));
            }
        }
        for (var i = 0; i < texts.size(); i++) {
            var t = texts.get(i);
            var h = hashes.get(i);
            if (h.isEmpty()) {
                out.add(t == null ? "" : t);
                continue;
            }
            var cached = known.get(h);
            if (cached == null) missing.put(h, t);
            out.add(cached);
        }
        if (!missing.isEmpty()) {
            // Through the queue, so that two pages asking for the same sentence at the
            // same moment render it once, and three small asks travel as one batch.
            var who = callerNow();
            var translated = new LinkedHashMap<String, String>();
            try {
                translated.putAll(queue.render(lang, missing, (batch, l) -> translateBatch(batch, l, who)));
                translated.putAll(whatTheQueueMissed(missing, translated, lang, who));
            } catch (ModelUnavailableException silent) {
                // The text stays in the language it was written in for this
                // render. It is translated on the next one, once the
                // enterprise answers again.
                log.warn("Translation: {} sentence(s) left as written — {}", missing.size(), silent.getMessage());
            }
            for (var i = 0; i < texts.size(); i++) {
                if (out.get(i) == null) {
                    var tr = translated.get(hashes.get(i));
                    out.set(i, tr == null ? texts.get(i) : tr);
                }
            }
        }
        return out;
    }

    /**
     * Whatever the queue could not render — it was not asked, it timed out —
     * done here, exactly as it was before the queue existed. A batch that
     * failed because the endpoint is down does not come back through here:
     * it ends the render instead (A1, 27 September).
     */
    private Map<String, String> whatTheQueueMissed(Map<String, String> missing, Map<String, String> translated,
                                                   String lang, com.isc.edrak.security.CallerIdentity who) {
        var done = new LinkedHashMap<String, String>();
        if (translated.size() >= missing.size()) {
            return done;
        }
        {
            {
                // Whatever the queue could not render — it was not asked, it timed out,
                // the model declined — is done here, exactly as it was before it existed.
                var batch = new LinkedHashMap<String, String>();
                var size = 0;
                for (var e : missing.entrySet()) {
                    if (translated.containsKey(e.getKey())) {
                        continue;
                    }
                    if (!batch.isEmpty() && (size + e.getValue().length() > BATCH_CHARS || batch.size() >= MAX_ITEMS)) {
                        done.putAll(translateBatch(batch, lang, who));
                        batch = new LinkedHashMap<>();
                        size = 0;
                    }
                    batch.put(e.getKey(), e.getValue());
                    size += e.getValue().length();
                }
                if (!batch.isEmpty()) done.putAll(translateBatch(batch, lang, who));
            }
        }
        return done;
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> translateBatch(Map<String, String> batch, String lang) {
        return translateBatch(batch, lang, callerNow());
    }

    private Map<String, String> translateBatch(Map<String, String> batch, String lang, com.isc.edrak.security.CallerIdentity caller) {
        var client = model.getIfAvailable();
        var result = new LinkedHashMap<String, String>();
        if (client == null || !client.configured()) {
            return result;
        }
        var keys = new ArrayList<>(batch.keySet());
        var items = new ArrayList<Map<String, String>>();
        for (var i = 0; i < keys.size(); i++) items.add(Map.of("i", String.valueOf(i), "t", batch.get(keys.get(i))));
        var target = "ar".equals(lang) ? "Iraqi Arabic — the spoken Iraqi dialect, as an Iraqi would say it, not Modern Standard Arabic" : "English";
        String prompt;
        try {
            prompt = "These are sentences from a business conversation about designing customer experiences (ISC is a company; EdrakQi, Labeeb, "
                    + "Gini and QiMAP are the names of its software assistants). Translate the text \"t\" of every item into " + target + ". "
                    + "Keep the meaning exact, keep line breaks and markdown, keep the names above and any reference codes unchanged, translate quoted "
                    + "titles too, keep numbers. Answer with a JSON array of objects {\"i\": <same index>, \"t\": <translation>}, same order and length, nothing else.\n\n"
                    + json.writeValueAsString(items);
        } catch (RuntimeException e) {
            return result;
        }
        try {
            var body = ask("You are a professional translator for ISC, an Iraqi financial-services company. You translate business conversation and user-interface sentences faithfully and naturally, adding nothing and dropping nothing.",
                    prompt, lang, caller).strip();
            if (body.isBlank()) {
                // The model declined (a safety classifier on one of the sentences, usually a false positive on plain
                // business text). Halve the batch to isolate it; a lone item that is still declined goes to the
                // in-boundary translator (Modern Standard Arabic) rather than staying in English.
                if (batch.size() > 1) {
                    var half = new ArrayList<>(batch.entrySet());
                    var a = new LinkedHashMap<String, String>();
                    var b = new LinkedHashMap<String, String>();
                    for (var i = 0; i < half.size(); i++) (i < half.size() / 2 ? a : b).put(half.get(i).getKey(), half.get(i).getValue());
                    result.putAll(translateBatch(a, lang, caller));
                    result.putAll(translateBatch(b, lang, caller));
                    return result;
                }
                var only = batch.entrySet().iterator().next();
                var fallback = inBoundary.getIfAvailable();
                if (fallback != null && "ar".equals(lang)) {
                    try {
                        var tr = fallback.translate(List.of(only.getValue()), "en", "ar").get(0);
                        if (tr != null && !tr.isBlank() && !tr.equals(only.getValue())) {
                            result.put(only.getKey(), tr);
                            jdbc.update("INSERT INTO console_translation (source_hash, lang, source, translated, created_at) VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                                    only.getKey(), lang, only.getValue(), tr, Timestamp.from(clock.instant()));
                            log.info("Translation: the model declined one sentence; the in-boundary translator rendered it");
                            return result;
                        }
                    } catch (RuntimeException notEither) {
                        log.warn("Translation: in-boundary fallback failed: {}", notEither.getMessage());
                    }
                }
                log.warn("Translation: one sentence declined by the model and not rendered otherwise");
                return result;
            }
            if (body.startsWith("```")) body = body.replaceAll("^```[a-z]*\\s*", "").replaceAll("\\s*```$", "");
            // The model may wrap the array in prose despite the instruction: take the outermost array.
            var open = body.indexOf('['); var close = body.lastIndexOf(']');
            if (open >= 0 && close > open) body = body.substring(open, close + 1);
            var parsed = json.readValue(body, List.class);
            var now = Timestamp.from(clock.instant());
            for (var o : parsed) {
                if (o instanceof Map<?, ?> m && m.get("t") != null) {
                    int i;
                    try { i = Integer.parseInt(String.valueOf(m.get("i"))); } catch (NumberFormatException bad) { continue; }
                    if (i < 0 || i >= keys.size()) continue;
                    var h = keys.get(i);
                    var tr = String.valueOf(m.get("t"));
                    result.put(h, tr);
                    jdbc.update("INSERT INTO console_translation (source_hash, lang, source, translated, created_at) VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                            h, lang, batch.get(h), tr, now);
                }
            }
        } catch (ModelUnavailableException silent) {
            throw silent;
        } catch (HeldWithinIsc held) {
            result.putAll(withinIsc(batch, lang));
        } catch (RuntimeException failure) {
            var why = failure.getMessage();
            if (policy.meansLater(why)) {
                // Not this sentence's fault and not this batch's. Every other
                // call in this render would meet the same outage.
                throw new ModelUnavailableException(why);
            }
            log.warn("Translation batch of {} item(s) failed: {}", batch.size(), why);
        }
        return result;
    }

    /**
     * A batch rendered by the in-boundary translator alone (Modern Standard Arabic rather than Iraqi): what is
     * held within ISC is still read in Arabic, and what nothing within ISC renders stays as it was written.
     */
    private Map<String, String> withinIsc(Map<String, String> batch, String lang) {
        var result = new LinkedHashMap<String, String>();
        var translator = inBoundary.getIfAvailable();
        if (translator == null || !"ar".equals(lang)) {
            log.info("Translation: {} sentence(s) left as written — held within ISC and nothing within it renders {}",
                    batch.size(), lang);
            return result;
        }
        var keys = new ArrayList<>(batch.keySet());
        try {
            var rendered = translator.translate(keys.stream().map(batch::get).toList(), "en", "ar");
            var now = Timestamp.from(clock.instant());
            for (var i = 0; i < keys.size() && i < rendered.size(); i++) {
                var tr = rendered.get(i);
                if (tr != null && !tr.isBlank() && !tr.equals(batch.get(keys.get(i)))) {
                    result.put(keys.get(i), tr);
                    jdbc.update("INSERT INTO console_translation (source_hash, lang, source, translated, created_at) VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                            keys.get(i), lang, batch.get(keys.get(i)), tr, now);
                }
            }
        } catch (RuntimeException failure) {
            log.warn("Translation: {} sentence(s) held within ISC were not rendered by the in-boundary translator: {}",
                    batch.size(), failure.getMessage());
        }
        return result;
    }

    static String hash(String text) {
        try {
            var d = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
