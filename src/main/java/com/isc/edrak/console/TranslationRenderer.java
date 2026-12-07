package com.isc.edrak.console;

import com.isc.edrak.ecosystem.McpDirectoryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Who renders the console in Arabic.
 *
 * <p>A model that only generates text — no streaming, no tool calls — cannot
 * carry a conversation, but it is exactly enough for this: a sentence in, a
 * sentence out. Labeeb's language MCP is one such, and pointing the Arabic
 * pass at it keeps the console's words inside ISC's own gateway instead of a
 * vendor's (ADR-047: the model is one, and it is not EdrakQi's).
 *
 * <p>A choice, never a silent switch: unset, the conversation's own model
 * renders as before, and an endpoint that fails a render falls back to it
 * rather than leaving the console half-English.
 */
@Component
public class TranslationRenderer {

    private static final Logger log = LoggerFactory.getLogger(TranslationRenderer.class);
    static final String KEY_ENDPOINT = "translation.renderer.endpoint";
    static final String KEY_TOOL = "translation.renderer.tool";
    /** What Labeeb's language MCP calls its one tool; another server may name it differently. */
    public static final String DEFAULT_TOOL = "generate_text";

    /**
     * Whether a tool's name says it generates text. Deliberately narrow: a
     * looser test ("anything containing complete") offered a marketplace's
     * checkout tool as a translator.
     */
    public static boolean generatesText(String tool) {
        if (tool == null) {
            return false;
        }
        var t = tool.toLowerCase(java.util.Locale.ROOT);
        return t.equals(DEFAULT_TOOL) || t.startsWith("generate_text") || t.equals("generate")
                || t.equals("completion") || t.equals("text_completion") || t.equals("chat_completion");
    }

    /** Which MCP renders the console's Arabic, and with which tool; empty means the conversation's model does. */
    public record Choice(UUID endpoint, String tool) {
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public TranslationRenderer(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public Optional<Choice> choice() {
        try {
            var rows = jdbc.queryForList("SELECT key, value FROM console_setting WHERE key IN (?, ?)", KEY_ENDPOINT, KEY_TOOL);
            String endpoint = null, tool = null;
            for (var r : rows) {
                if (KEY_ENDPOINT.equals(r.get("key"))) endpoint = String.valueOf(r.get("value"));
                if (KEY_TOOL.equals(r.get("key"))) tool = String.valueOf(r.get("value"));
            }
            if (endpoint == null || endpoint.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new Choice(UUID.fromString(endpoint), tool == null || tool.isBlank() ? DEFAULT_TOOL : tool));
        } catch (RuntimeException notYet) {
            return Optional.empty();
        }
    }

    /** Whether the chosen endpoint is ISC's own language endpoint, as the directory holds it now. */
    static boolean ownEndpoint(McpDirectoryService directory, UUID endpoint) {
        return directory.kindOf(endpoint).filter(k -> k == com.isc.edrak.ecosystem.McpEndpoint.Kind.LABEEB).isPresent();
    }

    /** A person chooses; a null endpoint hands the Arabic pass back to the conversation's model. */
    public Optional<Choice> choose(UUID endpoint, String tool, String by) {
        var now = Timestamp.from(clock.instant());
        for (var e : Map.of(KEY_ENDPOINT, endpoint == null ? "" : endpoint.toString(),
                KEY_TOOL, tool == null || tool.isBlank() ? DEFAULT_TOOL : tool.strip()).entrySet()) {
            jdbc.update("INSERT INTO console_setting (key, value, updated_by, updated_at) VALUES (?, ?, ?, ?) "
                    + "ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_by = EXCLUDED.updated_by, updated_at = EXCLUDED.updated_at",
                    e.getKey(), e.getValue(), by, now);
        }
        log.info("The console's Arabic is rendered by {} ({}), chosen by {}", endpoint == null ? "the conversation's model" : endpoint,
                tool == null ? DEFAULT_TOOL : tool, by);
        return choice();
    }

    /**
     * What a text-generation tool is asked. The three arguments Labeeb's
     * language MCP declares — a prompt, the role or rules, and the language to
     * force — are the three any such tool has; a server that names them
     * otherwise needs its own renderer rather than a guess here.
     */
    public static Map<String, Object> arguments(String system, String prompt, String lang) {
        var args = new LinkedHashMap<String, Object>();
        args.put("prompt", prompt);
        if (system != null && !system.isBlank()) {
            args.put("system", system);
        }
        if (lang != null && !lang.isBlank()) {
            args.put("language", "ar".equalsIgnoreCase(lang) ? "ar" : lang);
        }
        return args;
    }

    /**
     * Render through the chosen MCP. Empty when nothing is chosen, the tool is
     * not allowed, or the endpoint answers with an error — the caller then
     * falls back to the conversation's model, so a rendering never disappears.
     */
    public Optional<String> render(McpDirectoryService directory, com.isc.edrak.security.CallerIdentity caller,
                                   String system, String prompt, String lang) {
        var chosen = choice().orElse(null);
        if (chosen == null || directory == null || caller == null) {
            return Optional.empty();
        }
        // C-10: the Arabic pass carries the words a person reads, which have no classification of their own. Only ISC's
        // own language endpoint (LABEEB) renders them; any other falls back to the conversation's model, which holds
        // them to its ceiling (F-014).
        if (!ownEndpoint(directory, chosen.endpoint())) {
            log.warn("The Arabic pass is not rendered by {}: only ISC's own language endpoint renders what a person "
                    + "reads.", chosen.endpoint());
            return Optional.empty();
        }
        try {
            var result = directory.consult(chosen.endpoint(), chosen.tool(), arguments(system, prompt, lang), caller);
            if (!result.ok() || result.isError() || result.text() == null || result.text().isBlank()) {
                log.warn("The Arabic pass could not be rendered by {} ({}): {}", chosen.endpoint(), chosen.tool(),
                        result.text() == null ? "no answer" : result.text().substring(0, Math.min(160, result.text().length())));
                return Optional.empty();
            }
            return Optional.of(result.text());
        } catch (RuntimeException failure) {
            log.warn("The Arabic pass could not be rendered by {}: {}", chosen.endpoint(), failure.getMessage());
            return Optional.empty();
        }
    }
}
