package com.isc.edrak.console.model;

import com.anthropic.client.AnthropicClient;
import com.anthropic.models.messages.Message;
import com.isc.edrak.console.ConsoleChatProperties;
import com.isc.edrak.console.ConsoleChatService.ChatEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The conversation's model as a person chooses it from the console: provider
 * and model id kept in {@code console_setting}, keys from the environment
 * only. The environment's provider is the default; a choice made on the
 * console outlives a restart. A switch never touches a stored conversation.
 */
public final class SwitchableConversationModel implements ConversationModel {

    private static final Logger log = LoggerFactory.getLogger(SwitchableConversationModel.class);
    static final String KEY_PROVIDER = "conversation.provider";
    static final String KEY_MODEL = "conversation.model";

    public record Choice(String provider, String model) {
    }

    /** What the console shows: every provider, whether it has a credential, the models it suggests, and what is live. */
    public record Option(String provider, String label, boolean configured, String endpoint, List<String> suggested) {
    }

    private final ConsoleChatProperties properties;
    private final AnthropicClient anthropic;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final UnifiedEndpointStore unified;
    private volatile ConversationModel current;
    private volatile Choice choice;
    private volatile ModelCheck.Report lastReport;
    /**
     * LabeebLLM offers itself rather than being built from configuration here
     * (ADR-048 stage 3): it is an MCP endpoint, so it needs the directory, the
     * vault and a caller, none of which this class has or should have. It is
     * absent unless a deployment names an endpoint for it, which is what keeps
     * stage 3 off by default.
     */
    private volatile java.util.function.Supplier<ConversationModel> labeeb;

    public SwitchableConversationModel(ConsoleChatProperties properties, AnthropicClient anthropic, JdbcTemplate jdbc,
                                       Clock clock, UnifiedEndpointStore unified) {
        this.properties = properties;
        this.anthropic = anthropic;
        this.jdbc = jdbc;
        this.clock = clock;
        this.unified = unified;
        var stored = stored();
        this.choice = stored != null ? stored : new Choice(properties.providerOrDefault(), properties.activeModel());
        this.current = build(this.choice);
    }

    private Choice stored() {
        try {
            var rows = jdbc.queryForList("SELECT key, value FROM console_setting WHERE key IN (?, ?)", KEY_PROVIDER, KEY_MODEL);
            String p = null, m = null;
            for (var r : rows) {
                if (KEY_PROVIDER.equals(r.get("key"))) p = String.valueOf(r.get("value"));
                if (KEY_MODEL.equals(r.get("key"))) m = String.valueOf(r.get("value"));
            }
            return p == null ? null : new Choice(p, m);
        } catch (RuntimeException notYet) {
            return null; // the table arrives with V037; before it, the environment decides
        }
    }

    /**
     * LabeebLLM becomes available the moment its endpoint is named, and the
     * live choice is rebuilt if it was already waiting for it — a deployment
     * configured for {@code labeeb} starts with the provider chosen and the
     * endpoint arriving a moment later, in whatever order Spring builds beans.
     */
    public synchronized void offerLabeeb(java.util.function.Supplier<ConversationModel> factory) {
        this.labeeb = factory;
        if ("labeeb".equals(choice.provider())) {
            this.current = build(choice);
            if (current.configured()) {
                log.info("LabeebLLM is available and carries the conversation");
            } else {
                log.info("LabeebLLM is chosen and its MCP is not registered yet; the first turn after it is will find it");
            }
        }
    }

    private ConversationModel build(Choice c) {
        if ("labeeb".equals(c.provider())) {
            // Unnamed endpoint or a context that has not offered one yet: an adapter
            // that says plainly it is not configured, so the chat refuses to open
            // with a reason rather than failing at the first turn.
            var made = labeeb == null ? null : labeeb.get();
            return made == null ? new LabeebConversationModel(null, null, null, null, null, null) : made;
        }
        if ("unified".equals(c.provider())) {
            // ISC's one endpoint for language (ADR-047): address, model and bearer are the
            // console's settings, so it can be pointed at Labeeb the day Labeeb answers.
            var e = unified.endpoint();
            var model = c.model() == null || c.model().isBlank() ? e.model() : c.model();
            return new OpenAiConversationModel(e.baseUrl(), unified.credential(), model, false, "unified");
        }
        if ("openai".equals(c.provider())) {
            var o = properties.openai() == null ? new ConsoleChatProperties.OpenAi(null, null, null, false) : properties.openai();
            var model = c.model() == null || c.model().isBlank() ? (o.model() == null || o.model().isBlank() ? "gpt-5" : o.model()) : c.model();
            return new OpenAiConversationModel(o.baseUrl(), o.apiKey(), model, o.reasoning());
        }
        var model = c.model() == null || c.model().isBlank() ? properties.model() : c.model();
        return new AnthropicConversationModel(anthropic, model, properties.apiKey() != null && !properties.apiKey().isBlank());
    }

    /** The options a person can choose from, with the live one first. */
    public List<Option> options() {
        var o = properties.openai() == null ? new ConsoleChatProperties.OpenAi(null, null, null, false) : properties.openai();
        var openaiEndpoint = o.baseUrl() == null || o.baseUrl().isBlank() ? "https://api.openai.com/v1" : o.baseUrl();
        var openaiConfigured = (o.apiKey() != null && !o.apiKey().isBlank()) || !openaiEndpoint.startsWith("https://api.openai.com");
        var e = unified.endpoint();
        var labeebModel = labeeb == null ? null : labeeb.get();
        return List.of(
                new Option("unified", "ISC's own gateway — " + (e.set() ? e.label() : "none yet"),
                        e.set() && checkPassed(), e.set() ? e.baseUrl() : "—", e.set() ? List.of(e.model()) : List.of()),
                new Option("anthropic", "Claude (Anthropic)", properties.apiKey() != null && !properties.apiKey().isBlank(), "https://api.anthropic.com",
                        List.of("claude-opus-5", "claude-sonnet-5", "claude-haiku-4-5-20251001")),
                new Option("openai", "OpenAI-compatible (ChatGPT's models, Azure, an in-region server)", openaiConfigured, openaiEndpoint,
                        List.of("gpt-5", "gpt-5-mini", "gpt-4.1", "o4-mini")),
                // The model behind it is not disclosed per call, so there is one name to
                // offer and it is the endpoint's, not a model's (ADR-048 addendum, R4).
                new Option("labeeb", "LabeebLLM — ISC's own model over MCP (the model itself is not disclosed)",
                        labeebModel != null && labeebModel.configured(),
                        labeebModel instanceof LabeebConversationModel l && l.endpointId() != null ? "MCP " + l.endpointId() : "—",
                        List.of(LabeebConversationModel.DECLARED_MODEL)));
    }

    public Choice choice() {
        return choice;
    }

    /** A person's switch: refused when the provider has no credential in this environment. */
    public synchronized Choice switchTo(String provider, String model, String by) {
        var p = provider == null ? "" : provider.toLowerCase().strip();
        if (!p.equals("anthropic") && !p.equals("openai") && !p.equals("unified") && !p.equals("labeeb")) {
            throw new IllegalArgumentException("Unknown provider '" + provider + "': unified, anthropic, openai or labeeb.");
        }
        if (p.equals("unified")) {
            var e = unified.endpoint();
            if (!e.set()) {
                throw new IllegalStateException("ISC's one endpoint for language is not set: give it an address and a model on the console first.");
            }
            if (!checkPassed()) {
                throw new IllegalStateException("The endpoint has not passed its check: press \"Check it\" first — a model carries conversations "
                        + "only once it has shown that it answers, streams, calls a tool and speaks Iraqi Arabic.");
            }
        }
        var candidate = new Choice(p, model == null ? "" : model.strip());
        var built = build(candidate);
        if (!built.configured()) {
            if (p.equals("labeeb")) {
                // Nothing to put in the environment here: the way in is a registered MCP
                // with a kept credential, which is a person's act on the MCPs page.
                throw new IllegalStateException("LabeebLLM has no endpoint in this environment: register its MCP, allow "
                        + LabeebConversationModel.DEFAULT_TOOL + " on it, and name it in edrak.console.chat.labeeb.endpoint.");
            }
            throw new IllegalStateException("No credential for " + p + " in this environment: put " + (p.equals("openai") ? "OPENAI_API_KEY (or EDRAK_OPENAI_BASE_URL for an in-region server)" : "ANTHROPIC_API_KEY")
                    + " in the host's environment and restart; the choice is kept.");
        }
        var now = Timestamp.from(clock.instant());
        for (var e : Map.of(KEY_PROVIDER, candidate.provider(), KEY_MODEL, built.modelName()).entrySet()) {
            jdbc.update("INSERT INTO console_setting (key, value, updated_by, updated_at) VALUES (?, ?, ?, ?) "
                    + "ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_by = EXCLUDED.updated_by, updated_at = EXCLUDED.updated_at",
                    e.getKey(), e.getValue(), by, now);
        }
        this.choice = new Choice(candidate.provider(), built.modelName());
        this.current = built;
        log.info("Conversation model switched to {} {} by {}", choice.provider(), choice.model(), by);
        return choice;
    }

    /**
     * The model the conversation uses now. LabeebLLM is found by the name its
     * MCP is registered under, and that registration can come after this
     * process started: the console invites it, and the endpoint is resolved
     * late for exactly that reason. A placeholder built before the MCP existed
     * is replaced the first time the endpoint can be found; until then every
     * caller keeps hearing that it is not configured. Without this, the
     * placeholder built at start-up stayed for the life of the process.
     */
    private ConversationModel live() {
        var now = current;
        if (now.configured() || labeeb == null || !"labeeb".equals(choice.provider())) {
            return now;
        }
        synchronized (this) {
            if (!current.configured() && "labeeb".equals(choice.provider())) {
                var made = labeeb.get();
                if (made != null && made.configured()) {
                    current = made;
                    log.info("LabeebLLM is available and carries the conversation");
                }
            }
            return current;
        }
    }

    @Override
    public String provider() {
        return live().provider();
    }

    @Override
    public String modelName() {
        return live().modelName();
    }

    @Override
    public boolean configured() {
        return live().configured();
    }

    @Override
    public Message complete(Request request, Consumer<ChatEvent> emit) {
        return live().complete(request, emit);
    }

    /** Whether the model answering now counts its own tokens; LabeebLLM does not, and its counts are estimates. */
    @Override
    public boolean countsItsOwnTokens() {
        return live().countsItsOwnTokens();
    }

    /** Whether the endpoint as it stands now has passed its check: a check of an older address does not count. */
    public boolean checkPassed() {
        return unified.checkPassed();
    }

    /** The last check made in this process, for the console to show; the gate itself is {@link #checkPassed()}. */
    public ModelCheck.Report lastCheck() {
        return lastReport;
    }

    /**
     * Try the endpoint as it stands, without switching to it: does it answer,
     * stream, call a tool, speak Iraqi Arabic (ADR-047, {@link ModelCheck}).
     */
    public ModelCheck.Report check(String by) {
        var e = unified.endpoint();
        if (!e.set()) {
            throw new IllegalStateException("ISC's one endpoint for language is not set: give it an address and a model first.");
        }
        var mcp = unified.registeredMcp(e.baseUrl());
        if (mcp != null) {
            throw new IllegalStateException(UnifiedEndpointStore.whyNotAnMcp(mcp));
        }
        var candidate = build(new Choice("unified", e.model()));
        var report = ModelCheck.run(candidate, e.fingerprint(), clock.instant().toString());
        this.lastReport = report;
        String json = "";
        try {
            json = com.anthropic.core.ObjectMappers.jsonMapper().writeValueAsString(report);
        } catch (RuntimeException | com.fasterxml.jackson.core.JacksonException unwritable) {
            log.warn("The check of {} could not be written down: {}", e.baseUrl(), unwritable.getMessage());
        }
        unified.recordCheck(json, report.passed(), e.fingerprint(), by);
        log.info("Unified endpoint {} checked by {}: {}", e.baseUrl(), by, report.passed() ? "passed" : "not yet");
        return report;
    }

    public UnifiedEndpointStore.Endpoint endpoint() {
        return unified.endpoint();
    }

    public Map<String, Object> describe() {
        var out = new LinkedHashMap<String, Object>();
        out.put("provider", provider());
        out.put("model", modelName());
        out.put("configured", configured());
        out.put("options", options());
        var e = unified.endpoint();
        var mcp = unified.registeredMcp(e.baseUrl());
        out.put("unified", new java.util.LinkedHashMap<>(Map.of("label", e.label(), "baseUrl", e.baseUrl() == null ? "" : e.baseUrl(),
                "model", e.model() == null ? "" : e.model(), "dialect", e.dialect(), "set", e.set(),
                "checkPassed", checkPassed(), "isMcp", mcp == null ? "" : mcp)));
        var report = lastCheck();
        out.put("check", report == null ? Map.of() : report);
        return out;
    }
}
