package com.isc.edrak.console;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The console's agent chat (ADR-035 channel 1, in the browser).
 *
 * <p>Off by default, like the console itself: a chat is a place where a model
 * proposes into the store on a person's behalf, and that is asked for, not
 * inherited. Even when enabled it activates only if an API key is present, so
 * a deployment that sets the flag without the credential gets a tab that says
 * so rather than a stack trace.
 *
 * @param enabled       whether the chat exists at all
 * @param apiKey        the Anthropic API key, from the environment, never the tree
 * @param baseUrl       an alternative Messages API base URL; tests point it at a stub
 * @param model         the model behind the agent
 * @param effort        the effort level: low, medium, high, xhigh or max
 * @param maxTokens     the per-response output ceiling
 * @param maxToolRounds how many tool rounds one user message may cause before the
 *                      agent is asked to stop — a loop guard, not a budget
 * @param selfUrl       where the agent reaches this service's own MCP endpoint;
 *                      defaults to the local server port
 *
 * <p>The chat's agent credential is configured under the same prefix
 * ({@code key-ttl}, {@code exchange}) but bound by
 * {@code com.isc.edrak.access.ChatCredentialsProperties}: issuing a credential
 * is access's work, and the MCP directory needs it whether or not there is a
 * console.
 */
@ConfigurationProperties(prefix = "edrak.console.chat")
public record ConsoleChatProperties(
        boolean enabled,
        /** Which model answers: anthropic (default) or openai — any OpenAI-compatible endpoint. A configuration, not a dependency. */
        String provider,
        String apiKey,
        String baseUrl,
        String model,
        String effort,
        long maxTokens,
        int maxToolRounds,
        String selfUrl,
        Context context,
        OpenAi openai,
        /** ISC's own model over MCP (ADR-048 stage 3): offered only where a deployment names its endpoint. */
        Labeeb labeeb,
        /** The model that renders the console in Arabic (ADR-046 note): a smaller one, on the Anthropic provider — Opus-class models on some organisations sit behind a classifier that declines plain business sentences. */
        String translationModel) {

    /**
     * The OpenAI-compatible provider: OpenAI itself (ChatGPT's models), Azure
     * OpenAI, or an in-region server speaking the same wire (vLLM, Ollama, a
     * sovereign gateway). The key comes from the environment only.
     *
     * @param baseUrl   the endpoint root, {@code https://api.openai.com/v1} by default
     * @param apiKey    the bearer; may be empty for a local endpoint
     * @param model     the model id, e.g. gpt-5, gpt-4.1, or whatever the endpoint serves
     * @param reasoning whether the model takes {@code reasoning_effort} (o-series, gpt-5)
     */
    public record OpenAi(String baseUrl, String apiKey, String model, boolean reasoning) {
    }

    /**
     * LabeebLLM — ISC's own model, which is an MCP server and not an HTTP API,
     * so it is reached through a registered endpoint rather than a base URL and
     * a key. Nothing secret lives here: the way in is the credential a person
     * kept for that endpoint, held in EdrakQi's vault.
     *
     * @param endpoint the registered MCP's id in EdrakQi's own directory; blank
     *                 leaves the provider out of the console altogether, which
     *                 is what keeps ADR-048 stage 3 off by default
     * @param tool     the tool that writes the words — {@code generate_text}
     *                 unless the server names it otherwise
     * @param language the language to force on every turn (e.g. {@code ar-IQ});
     *                 blank leaves it to the instruction
     * @param model    what ISC calls the model behind the endpoint. The endpoint
     *                 does not report one per call, so whatever is put here is
     *                 recorded as gateway-declared and never as the endpoint's
     *                 own word (Architecture ruling R4, 25 September 2026)
     */
    public record Labeeb(String endpoint, String tool, String language, String model) {

        /** Whether a deployment has named an endpoint at all. */
        public boolean named() {
            return endpoint != null && !endpoint.isBlank();
        }
    }

    public String translationModelOrDefault() {
        return translationModel == null || translationModel.isBlank() ? "claude-sonnet-5" : translationModel;
    }

    public String providerOrDefault() {
        return provider == null || provider.isBlank() ? "anthropic" : provider.toLowerCase();
    }

    /**
     * How much of a conversation the model is handed each turn, and how the
     * rest is kept in reach - the token budget of the console (ADR-044 draft).
     *
     * @param toolResultMaxChars a tool result kept in history beyond this length is trimmed once the turn is
     *                           over - the model saw it whole when it mattered
     * @param foldAfterTokens    when the history the model would be sent exceeds this (estimated), the older
     *                           part is folded into a structured state of the conversation and archived
     * @param keepRecentTurns    how many of the person's most recent statements stay verbatim after a fold
     */
    public record Context(int toolResultMaxChars, int foldAfterTokens, int keepRecentTurns) {
        public Context {
            if (toolResultMaxChars <= 0) {
                toolResultMaxChars = 6_000;
            }
            if (foldAfterTokens <= 0) {
                foldAfterTokens = 40_000;
            }
            if (keepRecentTurns <= 0) {
                keepRecentTurns = 6;
            }
        }
    }

    public ConsoleChatProperties {
        if (model == null || model.isBlank()) {
            model = "claude-opus-5";
        }
        if (effort == null || effort.isBlank()) {
            effort = "high";
        }
        if (maxTokens <= 0) {
            maxTokens = 16_000;
        }
        if (maxToolRounds <= 0) {
            maxToolRounds = 25;
        }
        if (context == null) {
            context = new Context(0, 0, 0);
        }
        if (labeeb == null) {
            labeeb = new Labeeb(null, null, null, null);
        }
    }

    /** Enabled and credentialed for the chosen provider: the two conditions under which the agent exists. */
    public boolean active() {
        if (!enabled) {
            return false;
        }
        if ("openai".equals(providerOrDefault())) {
            var o = openai == null ? new OpenAi(null, null, null, false) : openai;
            var local = o.baseUrl() != null && !o.baseUrl().isBlank() && !o.baseUrl().startsWith("https://api.openai.com");
            return local || (o.apiKey() != null && !o.apiKey().isBlank());
        }
        if ("labeeb".equals(providerOrDefault())) {
            // The credential is the endpoint's, kept in the vault; what this
            // environment must supply is which endpoint.
            return labeeb.named();
        }
        return apiKey != null && !apiKey.isBlank();
    }

    /** The model id the chosen provider answers with. */
    public String activeModel() {
        if ("openai".equals(providerOrDefault())) {
            return openai == null || openai.model() == null || openai.model().isBlank() ? "gpt-5" : openai.model();
        }
        if ("labeeb".equals(providerOrDefault())) {
            // The endpoint's name, because the model behind it is not disclosed.
            return labeeb.model() == null || labeeb.model().isBlank() ? "LabeebLLM" : labeeb.model();
        }
        return model;
    }
}
