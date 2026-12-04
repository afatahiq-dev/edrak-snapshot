package com.isc.edrak.console.model;

import com.isc.edrak.ecosystem.McpCredentialVault;
import com.isc.edrak.ecosystem.McpEndpointStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The one endpoint ISC's agents and EdrakQi share for language — Labeeb's, or
 * any single gateway the enterprise puts in front of its models (ADR-047).
 * Where it lives, which model it serves and the bearer it needs are a person's
 * settings on the console, not the tree: the address in {@code console_setting},
 * the bearer sealed with the same vault the MCP endpoints use and never read
 * back out to a browser.
 *
 * <p>Nothing here decides that the conversation uses it — that is a switch, and
 * the switch is refused until a live check says the endpoint streams, calls a
 * tool and answers in Arabic ({@link ModelCheck}).
 */
@Component
public class UnifiedEndpointStore {

    static final String KEY_BASE_URL = "conversation.unified.base-url";
    static final String KEY_MODEL = "conversation.unified.model";
    static final String KEY_DIALECT = "conversation.unified.dialect";
    static final String KEY_CREDENTIAL = "conversation.unified.credential";
    static final String KEY_CHECK = "conversation.unified.check";
    static final String KEY_CHECK_PASSED = "conversation.unified.check-passed";
    static final String KEY_CHECK_FINGERPRINT = "conversation.unified.check-fingerprint";

    /**
     * @param baseUrl the endpoint root, e.g. {@code https://llm.example.com/v1}
     * @param model   the model id it serves
     * @param dialect the wire it speaks — {@code openai} (OpenAI-compatible chat completions) for now
     * @param label   what to call it on the console
     */
    public record Endpoint(String baseUrl, String model, String dialect, String label) {

        public boolean set() {
            return baseUrl != null && !baseUrl.isBlank() && model != null && !model.isBlank();
        }

        /** What a check is tied to: change the address, the model or the wire and the check must be run again. */
        public String fingerprint() {
            try {
                var digest = MessageDigest.getInstance("SHA-256")
                        .digest((baseUrl + "|" + model + "|" + dialect).getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(digest).substring(0, 16);
            } catch (Exception impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    private final JdbcTemplate jdbc;
    private final McpCredentialVault vault;
    private final Clock clock;
    private final ObjectProvider<McpEndpointStore> mcps;

    public UnifiedEndpointStore(JdbcTemplate jdbc, McpCredentialVault vault, Clock clock, ObjectProvider<McpEndpointStore> mcps) {
        this.jdbc = jdbc;
        this.vault = vault;
        this.clock = clock;
        this.mcps = mcps;
    }

    public Endpoint endpoint() {
        var s = settings();
        return new Endpoint(s.get(KEY_BASE_URL), s.get(KEY_MODEL),
                s.getOrDefault(KEY_DIALECT, "openai"), s.getOrDefault("conversation.unified.label", "Labeeb"));
    }

    /** The bearer, opened from the vault; empty when the endpoint needs none. */
    public String credential() {
        var sealed = settings().get(KEY_CREDENTIAL);
        if (sealed == null || sealed.isBlank()) {
            return "";
        }
        return vault.open(Base64.getDecoder().decode(sealed));
    }

    /**
     * A person sets the endpoint. The bearer is sealed and never returned; a
     * null bearer leaves the stored one alone, an empty one removes it.
     */
    public Endpoint set(String baseUrl, String model, String dialect, String label, String bearer, String by) {
        var d = dialect == null || dialect.isBlank() ? "openai" : dialect.toLowerCase().strip();
        if (!d.equals("openai")) {
            throw new IllegalArgumentException("Wire '" + d + "' is not spoken yet: openai (OpenAI-compatible chat completions). "
                    + "When the unified endpoint speaks another, it gets its own adapter.");
        }
        if (baseUrl == null || baseUrl.isBlank() || model == null || model.isBlank()) {
            throw new IllegalArgumentException("The endpoint needs an address and a model id.");
        }
        if (!baseUrl.startsWith("https://") && !baseUrl.startsWith("http://localhost") && !baseUrl.startsWith("http://127.")) {
            throw new IllegalArgumentException("The endpoint must be https, or local for a test.");
        }
        refuseAnMcpAddress(baseUrl.strip().replaceAll("/+$", ""));
        var values = new LinkedHashMap<String, String>();
        values.put(KEY_BASE_URL, baseUrl.strip().replaceAll("/+$", ""));
        values.put(KEY_MODEL, model.strip());
        values.put(KEY_DIALECT, d);
        values.put("conversation.unified.label", label == null || label.isBlank() ? "Labeeb" : label.strip());
        if (bearer != null) {
            if (bearer.isBlank()) {
                values.put(KEY_CREDENTIAL, "");
            } else if (!vault.available()) {
                throw new IllegalStateException("No secrets key in this environment: set EDRAK_MCP_SECRETS_KEY on the host, "
                        + "or leave the bearer empty for an endpoint that needs none.");
            } else {
                values.put(KEY_CREDENTIAL, Base64.getEncoder().encodeToString(
                        vault.seal(com.isc.edrak.ecosystem.Bearer.clean(bearer).token())));
            }
        }
        write(values, by);
        // The address changed, so whatever was checked before was a different endpoint.
        write(Map.of(KEY_CHECK, "", KEY_CHECK_PASSED, "false", KEY_CHECK_FINGERPRINT, ""), by);
        return endpoint();
    }

    /**
     * An MCP endpoint is a tool channel, not a language API, and ISC already
     * knows which addresses are MCP endpoints because a person registered them.
     * Saying so here costs one lookup and saves the person a failed check and
     * an unexplained 404 from somebody else's gateway.
     */
    private void refuseAnMcpAddress(String baseUrl) {
        var name = registeredMcp(baseUrl);
        if (name != null) {
            throw new IllegalArgumentException(whyNotAnMcp(name));
        }
    }

    /** The name of the registered MCP at this address, or null. */
    public String registeredMcp(String baseUrl) {
        var store = mcps.getIfAvailable();
        if (store == null || baseUrl == null || baseUrl.isBlank()) {
            return null;
        }
        var wanted = baseUrl.strip().replaceAll("/+$", "");
        try {
            for (var endpoint : store.all()) {
                var registered = (endpoint.url() + (endpoint.endpointPath() == null ? "" : endpoint.endpointPath()))
                        .replaceAll("/+$", "");
                if (registered.equalsIgnoreCase(wanted)) {
                    return endpoint.name();
                }
            }
        } catch (RuntimeException unavailable) {
            return null;
        }
        return null;
    }

    public static String whyNotAnMcp(String name) {
        return "That address is " + name + "'s MCP endpoint, registered on the MCPs page. MCP is how EdrakQi asks an agent "
                + "for tools — it is not a chat-completions API and has no /chat/completions, so it cannot carry a conversation "
                + "(it neither streams nor calls tools). A model behind an MCP tool belongs in \"Who renders the console in "
                + "Arabic\" below, which is made for exactly that.";
    }

    /** A person clears the endpoint: the address, the model, the sealed bearer and any check. */
    public void forget(String by) {
        write(Map.of(KEY_BASE_URL, "", KEY_MODEL, "", KEY_CREDENTIAL, "", KEY_CHECK, "",
                KEY_CHECK_PASSED, "false", KEY_CHECK_FINGERPRINT, ""), by);
    }

    /** The last check, as JSON, or empty. */
    public String lastCheck() {
        return settings().getOrDefault(KEY_CHECK, "");
    }

    public void recordCheck(String json, boolean passed, String fingerprint, String by) {
        write(Map.of(KEY_CHECK, json == null ? "" : json,
                KEY_CHECK_PASSED, String.valueOf(passed),
                KEY_CHECK_FINGERPRINT, fingerprint == null ? "" : fingerprint), by);
    }

    /**
     * Whether the endpoint <em>as it stands now</em> has passed its check: the
     * two facts the switch turns on, kept as their own settings so that a
     * change of how a report is written can never quietly open the gate.
     */
    public boolean checkPassed() {
        var s = settings();
        return "true".equals(s.get(KEY_CHECK_PASSED)) && endpoint().fingerprint().equals(s.get(KEY_CHECK_FINGERPRINT));
    }

    private void write(Map<String, String> values, String by) {
        var now = Timestamp.from(clock.instant());
        for (var e : values.entrySet()) {
            jdbc.update("INSERT INTO console_setting (key, value, updated_by, updated_at) VALUES (?, ?, ?, ?) "
                    + "ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_by = EXCLUDED.updated_by, updated_at = EXCLUDED.updated_at",
                    e.getKey(), e.getValue(), by, now);
        }
    }

    private Map<String, String> settings() {
        var out = new LinkedHashMap<String, String>();
        try {
            for (var row : jdbc.queryForList("SELECT key, value FROM console_setting WHERE key LIKE 'conversation.unified.%'")) {
                out.put(String.valueOf(row.get("key")), row.get("value") == null ? "" : String.valueOf(row.get("value")));
            }
        } catch (RuntimeException notYet) {
            // the table arrives with V037; before it there is no endpoint
        }
        return out;
    }
}
