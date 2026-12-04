package com.isc.edrak.console.model;

import com.anthropic.core.JsonValue;
import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.DirectCaller;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.TextBlock;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolUseBlock;
import com.anthropic.models.messages.Usage;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.isc.edrak.console.ConsoleChatService;
import com.isc.edrak.console.ConsoleChatService.ChatEvent;
import com.isc.edrak.console.ConversationContext;
import com.isc.edrak.ecosystem.McpDirectoryService;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * ISC's own model, LabeebLLM, carrying a whole conversation (ADR-048 stage 3).
 *
 * <p>Every other model EdrakQi can be pointed at is an HTTP API of its own.
 * This one is an MCP server with a single tool, {@code generate_text}, so the
 * conversation does not go out over a wire of its own: it goes through the
 * same registered endpoint, the same kept credential and the same audited
 * consult that any other MCP EdrakQi talks to uses
 * ({@link McpDirectoryService#consult}). Nothing here holds a secret; the
 * bearer is opened from the vault inside the directory and never reaches this
 * class.
 *
 * <p>Labeeb never runs a tool. It answers with {@code toolCalls} — what it
 * would like EdrakQi to run — and EdrakQi runs them under its own governance
 * and sends the results back as {@code messages}. That is the whole reason a
 * model behind one MCP tool can carry a governed conversation at all: the
 * trust boundary stays EdrakQi's, whichever syntax the model expresses intent
 * in (Architecture, 25 September 2026).
 *
 * <p>One thing a person will feel: only plain-text answers stream from this
 * endpoint. A turn that calls a tool, or that answers to a schema, arrives
 * whole. So the words are emitted as one delta rather than as they are
 * written — honest about what the endpoint does rather than faking a stream.
 */
public final class LabeebConversationModel implements ConversationModel {

    private static final Logger log = LoggerFactory.getLogger(LabeebConversationModel.class);
    private static final ObjectMapper JSON = ObjectMappers.jsonMapper();

    /** What LabeebLLM calls its one tool. */
    public static final String DEFAULT_TOOL = "generate_text";
    /**
     * What ISC may say about the model behind the endpoint. The endpoint does
     * not report a model per call, so this is ISC's word about its own
     * configuration and is recorded as gateway-declared, never as something
     * the endpoint confirmed (Architecture ruling R4).
     */
    public static final String DECLARED_MODEL = "LabeebLLM";

    /** The endpoint's stated ceilings, from its connection guide of 24 September 2026. */
    static final int MAX_TOOLS = 64;
    static final int MAX_MESSAGES = 200;
    static final int MAX_PROMPT_CHARS = 50_000;
    static final int MAX_BODY_CHARS = 1_000_000;

    /**
     * What is sent as the prompt when the turn EdrakQi is asking about is not a
     * person's sentence but the results of tools the model asked for. The
     * endpoint requires a prompt; the results themselves are already in
     * {@code messages}, so this only says which way to look.
     */
    static final String CONTINUE = "Continue from the tool results above.";

    private final McpDirectoryService directory;
    private final Supplier<CallerIdentity> caller;
    private final UUID endpoint;
    private final String tool;
    private final String language;
    private final String declaredModel;

    public LabeebConversationModel(McpDirectoryService directory, Supplier<CallerIdentity> caller, UUID endpoint,
                                   String tool, String language, String declaredModel) {
        this.directory = directory;
        this.caller = caller;
        this.endpoint = endpoint;
        this.tool = tool == null || tool.isBlank() ? DEFAULT_TOOL : tool.strip();
        this.language = language == null || language.isBlank() ? null : language.strip();
        this.declaredModel = declaredModel == null || declaredModel.isBlank() ? DECLARED_MODEL : declaredModel.strip();
    }

    @Override
    public String provider() {
        return "labeeb";
    }

    @Override
    public String modelName() {
        return declaredModel;
    }

    /**
     * There is no key to check here: the credential for the endpoint is the
     * one a person kept on the MCPs page, and the directory refuses the
     * consult without it. What must be true for this adapter to work at all is
     * that an endpoint has been named.
     */
    @Override
    public boolean configured() {
        return directory != null && endpoint != null;
    }

    public UUID endpointId() {
        return endpoint;
    }

    @Override
    public Message complete(Request request, Consumer<ChatEvent> emit) {
        if (!configured()) {
            throw new IllegalStateException("LabeebLLM has no endpoint in this environment: register its MCP on the MCPs page, "
                    + "allow " + tool + " on it, and name it in edrak.console.chat.labeeb.endpoint.");
        }
        // The words reach the person as they are written, when the endpoint
        // writes them that way. It streams a plain answer and returns a turn
        // that calls tools whole, so what arrives here arrives when it can —
        // and a turn that streamed nothing is shown exactly as it was before.
        var streamed = new java.util.concurrent.atomic.AtomicInteger();
        var ask = arguments(request);
        refuseIfNothingToDo(ask);
        var result = directory.consult(endpoint, tool, ask, caller.get(), piece -> {
            streamed.incrementAndGet();
            emit.accept(ChatEvent.of("delta", "text", piece));
        });
        if (!result.ok()) {
            throw new IllegalStateException("LabeebLLM did not answer: " + clip(result.text(), 600));
        }
        if (result.isError()) {
            // A schema mismatch arrives this way too, after the endpoint has already
            // retried once with the mismatches in hand. There is nothing left to try.
            throw new IllegalStateException("LabeebLLM refused the turn: " + clip(result.text(), 600));
        }
        return answer(result, emit, streamed.get(), estimatedTokens(ask));
    }

    /**
     * The endpoint counts nothing back — no usage in the result, its
     * structured content or its {@code _meta} (probed raw from EdrakDev,
     * 11 October 2026). So the console's cost widget read zero for every
     * LabeebLLM turn. The counts are EdrakQi's own estimate instead, from the
     * same language-aware rule that decides when to fold, and are marked as
     * estimates wherever they are shown ({@link #countsItsOwnTokens()}).
     */
    @Override
    public boolean countsItsOwnTokens() {
        return false;
    }

    /** Roughly what the endpoint was handed: the whole body of the call, as it went. */
    static long estimatedTokens(Map<String, Object> ask) {
        try {
            return ConversationContext.estimateTokens(JSON.writeValueAsString(ask));
        } catch (com.fasterxml.jackson.core.JacksonException unmeasurable) {
            return 0L;
        }
    }

    // ── the canonical transcript → generate_text's arguments ───────────────

    /** The whole ask in one map: what to say, what was said, and what EdrakQi can be asked to run. */
    Map<String, Object> arguments(Request request) {
        var messages = new ArrayList<Map<String, Object>>();
        for (var param : request.history()) {
            messages.addAll(toWire(param));
        }
        var control = takeControl(messages);
        var prompt = takePrompt(messages);
        if (prompt.length() > MAX_PROMPT_CHARS) {
            throw new IllegalStateException("The turn is " + prompt.length() + " characters and LabeebLLM takes "
                    + MAX_PROMPT_CHARS + ": shorten what is being asked, or fold the conversation.");
        }
        var args = new LinkedHashMap<String, Object>();
        args.put("prompt", prompt);
        var system = (request.system() == null ? "" : request.system().strip());
        if (!control.isEmpty()) {
            system = system.isEmpty() ? control : system + "\n\n" + control;
        }
        if (!system.isBlank()) {
            args.put("system", system);
        }
        if (language != null) {
            args.put("language", language);
        }
        var tools = request.tools();
        if (!tools.isEmpty()) {
            if (tools.size() > MAX_TOOLS) {
                log.warn("LabeebLLM takes {} tools and EdrakQi offered {}; the last {} were not sent",
                        MAX_TOOLS, tools.size(), tools.size() - MAX_TOOLS);
                tools = tools.subList(0, MAX_TOOLS);
            }
            args.put("tools", tools.stream().map(LabeebConversationModel::toWire).toList());
        }
        var kept = trim(messages);
        if (!kept.isEmpty()) {
            args.put("messages", kept);
        }
        var size = sizeOf(args);
        if (size > MAX_BODY_CHARS) {
            throw new IllegalStateException("The turn is " + size + " characters and LabeebLLM takes " + MAX_BODY_CHARS
                    + ": the conversation must be folded before it can be carried by this endpoint.");
        }
        return args;
    }

    /** Whether the enterprise would be asked to generate nothing at all. */
    /**
     * A call with nothing in it is refused here rather than at the
     * enterprise, which refuses it anyway (A5, 27 September).
     */
    void refuseIfNothingToDo(Map<String, Object> ask) {
        if (nothingToDo(ask)) {
            throw new IllegalStateException("There is nothing to generate: the turn carries no prompt, "
                    + "no messages and no instruction.");
        }
    }

    private static boolean nothingToDo(Map<String, Object> ask) {
        var prompt = String.valueOf(ask.getOrDefault("prompt", ""));
        var hasPrompt = !prompt.isBlank() && !CONTINUE.equals(prompt);
        var messages = ask.get("messages");
        var hasMessages = messages instanceof List<?> list && !list.isEmpty();
        // An instruction is work. EdrakQi speaks first: the opening turn of
        // every conversation carries no person's sentence and no history,
        // only the charter, the role and the agenda — and since those were
        // lifted into `system` where instructions belong (A3), this guard
        // read the turn as empty and refused to make the call. Every new
        // console conversation from 28 September opened and then said
        // nothing. Labeeb's A5 was about a call with nothing at all in it:
        // {"prompt": "", "system": "", "language": ""}.
        var system = String.valueOf(ask.getOrDefault("system", ""));
        return !hasPrompt && !hasMessages && system.isBlank();
    }

    /**
     * EdrakQi's own instructions travel as instructions.
     *
     * <p>The charter, the role the person acts in, the language to answer in:
     * these were written into the conversation as turns, and the newest turn
     * becomes the {@code prompt}. Labeeb treats {@code prompt} as caller data
     * — fenced and untrusted by design — so instructions placed there are
     * followed less reliably and can read as an attempt to change the
     * assistant, which is how EdrakQi's own charter came to trip Labeeb's
     * conversation policy on 27 September (A3).
     *
     * <p>They are lifted out of the transcript here and joined to
     * {@code system}. The folded conversation stays where it is: it is
     * material to work on, not an instruction, however it is marked.
     */
    private static String takeControl(List<Map<String, Object>> messages) {
        var control = new StringBuilder();
        var walk = messages.iterator();
        while (walk.hasNext()) {
            var m = walk.next();
            if (!"user".equals(m.get("role")) || !(m.get("content") instanceof String said)) {
                continue;
            }
            if (said.startsWith(ConsoleChatService.FOLD_PREFIX)) {
                continue;
            }
            if (said.startsWith(ConsoleChatService.CONTROL_PREFIX)) {
                append(control, said.substring(ConsoleChatService.CONTROL_PREFIX.length()));
                walk.remove();
                continue;
            }
            // A rule can also ride along behind a person's own sentence — the
            // language to answer in is appended to what they typed. The
            // sentence is theirs and stays; the rule is ours and goes.
            var at = said.indexOf("\n\n" + ConsoleChatService.CONTROL_PREFIX);
            if (at >= 0) {
                append(control, said.substring(at + 2 + ConsoleChatService.CONTROL_PREFIX.length()));
                m.put("content", said.substring(0, at).stripTrailing());
            }
        }
        return control.toString();
    }

    private static void append(StringBuilder control, String rule) {
        var said = rule.strip();
        if (said.isEmpty()) {
            return;
        }
        if (!control.isEmpty()) {
            control.append("\n\n");
        }
        control.append(said);
    }

    /**
     * The newest turn becomes the prompt when it is a person's sentence, and
     * is then not repeated in the history. When the newest turn is a set of
     * tool results there is no sentence to promote, so they stay where they
     * belong and the prompt only points at them.
     */
    private static String takePrompt(List<Map<String, Object>> messages) {
        if (messages.isEmpty()) {
            return CONTINUE;
        }
        var last = messages.get(messages.size() - 1);
        if ("user".equals(last.get("role")) && last.get("content") instanceof String said && !said.isBlank()) {
            messages.remove(messages.size() - 1);
            return said;
        }
        return CONTINUE;
    }

    /**
     * The endpoint takes two hundred messages. Past that the oldest go, and
     * with them any tool answer whose assistant turn has just gone — a tool
     * result with nothing it answers is noise the model has to explain to
     * itself.
     */
    private static List<Map<String, Object>> trim(List<Map<String, Object>> messages) {
        if (messages.size() <= MAX_MESSAGES) {
            return messages;
        }
        var kept = new ArrayList<>(messages.subList(messages.size() - MAX_MESSAGES, messages.size()));
        while (!kept.isEmpty() && "tool".equals(kept.get(0).get("role"))) {
            kept.remove(0);
        }
        log.warn("The conversation is {} messages and LabeebLLM takes {}; the oldest were left behind", messages.size(), MAX_MESSAGES);
        return kept;
    }

    /**
     * One canonical message becomes one or more of Labeeb's: a tool result is
     * a turn of its own there, answering exactly one call by its id, as it is
     * on every wire that separates the two.
     */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> toWire(MessageParam param) {
        var m = JSON.convertValue(param, Map.class);
        var role = String.valueOf(m.get("role"));
        var out = new ArrayList<Map<String, Object>>();
        var content = m.get("content");
        if (content instanceof String s) {
            out.add(said(role, s));
            return out;
        }
        if (!(content instanceof List<?> blocks)) {
            return out;
        }
        var text = new StringBuilder();
        var toolCalls = new ArrayList<Map<String, Object>>();
        for (var b : blocks) {
            if (!(b instanceof Map<?, ?> block)) continue;
            switch (String.valueOf(block.get("type"))) {
                case "text" -> {
                    if (!text.isEmpty()) text.append("\n");
                    text.append(String.valueOf(block.get("text")));
                }
                case "tool_use" -> toolCalls.add(Map.of(
                        "id", String.valueOf(block.get("id")),
                        "name", String.valueOf(block.get("name")),
                        "arguments", block.get("input") == null ? Map.of() : block.get("input")));
                case "tool_result" -> {
                    if (!text.isEmpty()) {
                        out.add(said(role, text.toString()));
                        text.setLength(0);
                    }
                    var answer = new LinkedHashMap<String, Object>();
                    answer.put("role", "tool");
                    answer.put("toolCallId", String.valueOf(block.get("tool_use_id")));
                    answer.put("content", (Boolean.TRUE.equals(block.get("is_error")) ? "ERROR: " : "") + flatten(block.get("content")));
                    out.add(answer);
                }
                default -> { /* thinking blocks are Anthropic's own; nothing of them travels */ }
            }
        }
        if ("assistant".equals(role)) {
            if (!text.isEmpty() || !toolCalls.isEmpty()) {
                var turn = new LinkedHashMap<String, Object>();
                turn.put("role", "assistant");
                turn.put("content", text.toString());
                if (!toolCalls.isEmpty()) turn.put("toolCalls", toolCalls);
                out.add(turn);
            }
        } else if (!text.isEmpty()) {
            out.add(said(role, text.toString()));
        }
        return out;
    }

    /** A tool declaration as Labeeb takes it: the name it may ask for, why, and what it must give. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> toWire(Tool tool) {
        var m = JSON.convertValue(tool, Map.class);
        var declared = new LinkedHashMap<String, Object>();
        declared.put("name", String.valueOf(m.get("name")));
        declared.put("description", m.get("description") == null ? "" : String.valueOf(m.get("description")));
        var schema = m.get("input_schema") instanceof Map<?, ?> s
                ? new LinkedHashMap<String, Object>((Map<String, Object>) s)
                : new LinkedHashMap<String, Object>();
        schema.putIfAbsent("type", "object");
        schema.putIfAbsent("properties", Map.of());
        declared.put("inputSchema", schema);
        return declared;
    }

    // ── generate_text's answer → the canonical transcript ──────────────────

    /**
     * The answer in the shape the rest of the console reads: the words, then
     * whatever the model would like run. The model is deliberately left
     * unnamed — the endpoint does not say which model answered, and a name put
     * here would be read downstream as the endpoint's own word for it.
     */
    private Message answer(McpDirectoryService.CallResult result, Consumer<ChatEvent> emit, int streamedPieces,
                           long inputTokens) {
        var structured = result.structured() instanceof Map<?, ?> m ? m : Map.<String, Object>of();
        // The structured answer is the answer. Its "text" is empty when the
        // model only asked for tools, and that emptiness is the truth — the
        // endpoint then repeats the whole envelope in content[0].text so that a
        // text-only client still sees the calls. Falling back to it here put
        // {"text":"","toolCalls":[…]} in front of a person as though EdrakQi had
        // said it. Measured on staging, 25 September, the first turn this model
        // carried. So the plain text is read only when there is no structured
        // answer at all.
        var text = structured.isEmpty() ? (result.text() == null ? "" : result.text()) : text(structured.get("text"));
        var calls = calls(structured.get("toolCalls"));
        if (!text.isBlank() && streamedPieces == 0) {
            // Only what the person has not already read. A streamed answer has
            // arrived piece by piece; repeating it whole here would print it
            // twice.
            emit.accept(ChatEvent.of("delta", "text", text));
        }
        var blocks = new ArrayList<ContentBlock>();
        if (!text.isBlank()) {
            blocks.add(ContentBlock.ofText(TextBlock.builder().text(text).citations(Optional.empty()).build()));
        }
        blocks.addAll(calls);
        return Message.builder()
                .id("labeeb-" + System.nanoTime())
                .content(blocks)
                .model("")
                .role(JsonValue.from("assistant"))
                .type(JsonValue.from("message"))
                .stopReason(calls.isEmpty() ? StopReason.END_TURN : StopReason.TOOL_USE)
                .stopSequence(Optional.empty())
                .stopDetails(Optional.empty())
                .container(Optional.empty())
                // The endpoint counts nothing back. These are EdrakQi's
                // estimate, and countsItsOwnTokens() says so to everything that
                // records or shows them, so they are never read as a measurement.
                .usage(Usage.builder()
                        .inputTokens(inputTokens)
                        .outputTokens(estimatedOutputTokens(text, structured.get("toolCalls")))
                        .cacheReadInputTokens(0L)
                        .cacheCreationInputTokens(0L)
                        .cacheCreation(Optional.empty())
                        .serverToolUse(Optional.empty())
                        .serviceTier(Optional.empty())
                        .inferenceGeo(Optional.empty())
                        .outputTokensDetails(Optional.empty())
                        .build())
                .build();
    }

    /** Roughly what the endpoint wrote: the words, and any tool calls as they came back. */
    static long estimatedOutputTokens(String text, Object toolCalls) {
        var tokens = (long) ConversationContext.estimateTokens(text == null ? "" : text);
        if (toolCalls instanceof List<?> list && !list.isEmpty()) {
            try {
                tokens += ConversationContext.estimateTokens(JSON.writeValueAsString(list));
            } catch (com.fasterxml.jackson.core.JacksonException unmeasurable) {
                // the words alone, then
            }
        }
        return tokens;
    }

    @SuppressWarnings("unchecked")
    private static List<ContentBlock> calls(Object asked) {
        var out = new ArrayList<ContentBlock>();
        if (!(asked instanceof List<?> list)) {
            return out;
        }
        var n = 0;
        for (var entry : list) {
            if (!(entry instanceof Map<?, ?> call)) continue;
            n++;
            var id = call.get("id") == null ? "labeeb_" + n : String.valueOf(call.get("id"));
            var name = call.get("name") == null ? "" : String.valueOf(call.get("name"));
            Map<String, Object> input = Map.of();
            var raw = call.get("arguments");
            if (raw instanceof Map<?, ?> given) {
                input = (Map<String, Object>) given;
            } else if (raw instanceof String json && !json.isBlank()) {
                try {
                    input = JSON.readValue(json, Map.class);
                } catch (com.fasterxml.jackson.core.JacksonException unreadable) {
                    log.warn("LabeebLLM asked for {} with arguments that could not be read; passed empty", name);
                }
            }
            out.add(ContentBlock.ofToolUse(ToolUseBlock.builder()
                    .id(id)
                    .name(name)
                    .input(JsonValue.from(input))
                    .caller(DirectCaller.builder().build())
                    .build()));
        }
        return out;
    }

    // ── small helpers ──────────────────────────────────────────────────────

    private static Map<String, Object> said(String role, String content) {
        var m = new LinkedHashMap<String, Object>();
        m.put("role", role);
        m.put("content", content);
        return m;
    }

    /** A tool result may be a sentence or a list of blocks; the model reads words either way. */
    private static String flatten(Object content) {
        if (content instanceof String s) {
            return s;
        }
        var sb = new StringBuilder();
        if (content instanceof List<?> parts) {
            for (var p : parts) {
                if (p instanceof Map<?, ?> pm && "text".equals(pm.get("type"))) sb.append(pm.get("text"));
            }
        }
        return sb.toString();
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static int sizeOf(Map<String, Object> args) {
        try {
            return JSON.writeValueAsString(args).length();
        } catch (com.fasterxml.jackson.core.JacksonException unmeasurable) {
            return 0;
        }
    }

    private static String clip(String s, int n) {
        if (s == null || s.isBlank()) {
            return "no reason given";
        }
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }
}
