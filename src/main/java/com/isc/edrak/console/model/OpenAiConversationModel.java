package com.isc.edrak.console.model;

import com.anthropic.core.JsonValue;
import com.anthropic.core.ObjectMappers;
import com.anthropic.models.messages.ContentBlock;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.TextBlock;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolUseBlock;
import com.anthropic.models.messages.Usage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.isc.edrak.console.ConsoleChatService.ChatEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Any model behind an OpenAI-compatible Chat Completions endpoint — OpenAI
 * itself (ChatGPT's models), Azure OpenAI, or an in-region / on-premise
 * server that speaks the same wire (vLLM, Ollama, a sovereign gateway).
 * Translates the canonical transcript to that wire and the answer back:
 * text, tool calls (function calling), usage with cached prompt tokens.
 * Reasoning models take {@code reasoning_effort}; their reasoning is not
 * streamed by this API, so no thinking deltas are emitted.
 *
 * <p>Plain {@link HttpClient} and the SDK's Jackson mapper: no new
 * dependency for a provider that may change tomorrow.
 */
public final class OpenAiConversationModel implements ConversationModel {

    private static final Logger log = LoggerFactory.getLogger(OpenAiConversationModel.class);
    private static final ObjectMapper JSON = ObjectMappers.jsonMapper();

    private final HttpClient http;
    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final boolean reasoning;
    /** What this adapter is called on the console: "openai", or "unified" when it serves ISC's one endpoint. */
    private final String providerName;

    public OpenAiConversationModel(String baseUrl, String apiKey, String model, boolean reasoning) {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build(), baseUrl, apiKey, model, reasoning, "openai");
    }

    public OpenAiConversationModel(String baseUrl, String apiKey, String model, boolean reasoning, String providerName) {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build(), baseUrl, apiKey, model, reasoning, providerName);
    }

    OpenAiConversationModel(HttpClient http, String baseUrl, String apiKey, String model, boolean reasoning) {
        this(http, baseUrl, apiKey, model, reasoning, "openai");
    }

    OpenAiConversationModel(HttpClient http, String baseUrl, String apiKey, String model, boolean reasoning, String providerName) {
        this.http = http;
        this.baseUrl = baseUrl == null || baseUrl.isBlank() ? "https://api.openai.com/v1" : baseUrl.replaceAll("/+$", "");
        this.apiKey = apiKey == null ? "" : apiKey;
        this.model = model;
        this.reasoning = reasoning;
        this.providerName = providerName == null || providerName.isBlank() ? "openai" : providerName;
    }

    @Override
    public String provider() {
        return providerName;
    }

    @Override
    public String modelName() {
        return model;
    }

    @Override
    public boolean configured() {
        // A local or gateway endpoint may need no key; a public one always does.
        return !apiKey.isBlank() || !baseUrl.startsWith("https://api.openai.com");
    }

    public String endpoint() {
        return baseUrl;
    }

    @Override
    public Message complete(Request request, Consumer<ChatEvent> emit) {
        var body = new LinkedHashMap<String, Object>();
        body.put("model", model);
        body.put("stream", true);
        body.put("stream_options", Map.of("include_usage", true));
        body.put("max_completion_tokens", request.maxTokens());
        if (reasoning && request.thinking()) {
            body.put("reasoning_effort", switch (request.effort() == null ? "high" : request.effort().toLowerCase()) {
                case "low" -> "low";
                case "medium" -> "medium";
                default -> "high";
            });
        }
        var messages = new ArrayList<Map<String, Object>>();
        messages.add(Map.of("role", "system", "content", request.system()));
        for (var param : request.history()) {
            messages.addAll(toWire(param));
        }
        body.put("messages", messages);
        if (!request.tools().isEmpty()) {
            body.put("tools", request.tools().stream().map(OpenAiConversationModel::toWire).toList());
        }
        HttpRequest req;
        try {
            var rb = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                    .timeout(Duration.ofMinutes(10))
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body), StandardCharsets.UTF_8));
            if (!apiKey.isBlank()) {
                rb.header("Authorization", "Bearer " + apiKey);
            }
            req = rb.build();
        } catch (IOException e) {
            throw new IllegalStateException("Could not build the request for " + model + ": " + e.getMessage(), e);
        }
        HttpResponse<java.util.stream.Stream<String>> response;
        try {
            response = http.send(req, HttpResponse.BodyHandlers.ofLines());
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("The model endpoint did not answer: " + e.getMessage(), e);
        }
        if (response.statusCode() / 100 != 2) {
            var detail = response.body().limit(20).reduce("", (a, b) -> a + b);
            throw new IllegalStateException("The model endpoint refused (" + response.statusCode() + "): " + clip(detail, 400));
        }
        var text = new StringBuilder();
        var calls = new TreeMap<Integer, ToolCall>();
        String finish = null;
        long prompt = 0, completion = 0, cached = 0;
        try (var lines = response.body()) {
            for (var it = lines.iterator(); it.hasNext(); ) {
                var line = it.next();
                if (!line.startsWith("data:")) continue;
                var data = line.substring(5).strip();
                if (data.isEmpty() || data.equals("[DONE]")) continue;
                JsonNode chunk;
                try {
                    chunk = JSON.readTree(data);
                } catch (IOException bad) {
                    continue;
                }
                var usage = chunk.path("usage");
                if (usage.isObject()) {
                    prompt = usage.path("prompt_tokens").asLong(prompt);
                    completion = usage.path("completion_tokens").asLong(completion);
                    cached = usage.path("prompt_tokens_details").path("cached_tokens").asLong(cached);
                }
                var choice = chunk.path("choices").path(0);
                if (choice.isMissingNode()) continue;
                var delta = choice.path("delta");
                var content = delta.path("content");
                if (content.isTextual() && !content.asText().isEmpty()) {
                    text.append(content.asText());
                    emit.accept(ChatEvent.of("delta", "text", content.asText()));
                }
                for (var tc : delta.path("tool_calls")) {
                    var index = tc.path("index").asInt(0);
                    var call = calls.computeIfAbsent(index, i -> new ToolCall());
                    if (tc.hasNonNull("id")) call.id = tc.get("id").asText();
                    var fn = tc.path("function");
                    if (fn.hasNonNull("name")) call.name = fn.get("name").asText();
                    if (fn.hasNonNull("arguments")) call.arguments.append(fn.get("arguments").asText());
                }
                if (choice.hasNonNull("finish_reason")) finish = choice.get("finish_reason").asText();
            }
        }
        var blocks = new ArrayList<ContentBlock>();
        if (!text.isEmpty()) {
            blocks.add(ContentBlock.ofText(TextBlock.builder().text(text.toString()).citations(Optional.empty()).build()));
        }
        var n = 0;
        for (var call : calls.values()) {
            n++;
            Map<String, Object> input;
            try {
                input = call.arguments.isEmpty() ? Map.of() : JSON.readValue(call.arguments.toString(), Map.class);
            } catch (IOException bad) {
                log.warn("Tool call {} carried unreadable arguments; passed empty", call.name);
                input = Map.of();
            }
            blocks.add(ContentBlock.ofToolUse(ToolUseBlock.builder()
                    .id(call.id == null ? "call_" + n : call.id)
                    .name(call.name == null ? "" : call.name)
                    .input(JsonValue.from(input))
                    .caller(com.anthropic.models.messages.DirectCaller.builder().build())
                    .build()));
        }
        var stop = !calls.isEmpty() ? StopReason.TOOL_USE
                : "length".equals(finish) ? StopReason.MAX_TOKENS
                : "content_filter".equals(finish) ? StopReason.REFUSAL
                : StopReason.END_TURN;
        return Message.builder()
                .id("chatcmpl-" + System.nanoTime())
                .content(blocks)
                .model(model)
                .role(JsonValue.from("assistant"))
                .type(JsonValue.from("message"))
                .stopReason(stop)
                .stopSequence(Optional.empty())
                .stopDetails(Optional.empty())
                .container(Optional.empty())
                .usage(Usage.builder()
                        .inputTokens(Math.max(0, prompt - cached))
                        .outputTokens(completion)
                        .cacheReadInputTokens(cached)
                        .cacheCreationInputTokens(0L)
                        .cacheCreation(Optional.empty())
                        .serverToolUse(Optional.empty())
                        .serviceTier(Optional.empty())
                        .inferenceGeo(Optional.empty())
                        .outputTokensDetails(Optional.empty())
                        .build())
                .build();
    }

    private static final class ToolCall {
        String id;
        String name;
        final StringBuilder arguments = new StringBuilder();
    }

    // ── the canonical transcript → the OpenAI wire ─────────────────────────

    /** One Anthropic message becomes one or more OpenAI messages: tool results are messages of their own there. */
    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> toWire(MessageParam param) {
        var m = JSON.convertValue(param, Map.class);
        var role = String.valueOf(m.get("role"));
        var out = new ArrayList<Map<String, Object>>();
        var content = m.get("content");
        if (content instanceof String s) {
            out.add(msg(role, s));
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
                case "tool_use" -> {
                    String args;
                    try {
                        args = JSON.writeValueAsString(block.get("input") == null ? Map.of() : block.get("input"));
                    } catch (IOException e) {
                        args = "{}";
                    }
                    toolCalls.add(Map.of("id", String.valueOf(block.get("id")), "type", "function",
                            "function", Map.of("name", String.valueOf(block.get("name")), "arguments", args)));
                }
                case "tool_result" -> {
                    // Text before it, if any, goes first as the user's words; then the result as a tool message.
                    if (!text.isEmpty()) {
                        out.add(msg(role, text.toString()));
                        text.setLength(0);
                    }
                    var rc = block.get("content");
                    var result = new StringBuilder();
                    if (rc instanceof String s) {
                        result.append(s);
                    } else if (rc instanceof List<?> parts) {
                        for (var p : parts) {
                            if (p instanceof Map<?, ?> pm && "text".equals(pm.get("type"))) result.append(pm.get("text"));
                        }
                    }
                    var tm = new LinkedHashMap<String, Object>();
                    tm.put("role", "tool");
                    tm.put("tool_call_id", String.valueOf(block.get("tool_use_id")));
                    tm.put("content", (Boolean.TRUE.equals(block.get("is_error")) ? "ERROR: " : "") + result);
                    out.add(tm);
                }
                default -> { /* thinking and redacted_thinking are the other provider's; nothing to carry */ }
            }
        }
        if ("assistant".equals(role)) {
            var am = new LinkedHashMap<String, Object>();
            am.put("role", "assistant");
            am.put("content", text.isEmpty() ? null : text.toString());
            if (!toolCalls.isEmpty()) am.put("tool_calls", toolCalls);
            if (am.get("content") != null || !toolCalls.isEmpty()) out.add(am);
        } else if (!text.isEmpty()) {
            out.add(msg(role, text.toString()));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> toWire(Tool tool) {
        var m = JSON.convertValue(tool, Map.class);
        var fn = new LinkedHashMap<String, Object>();
        fn.put("name", String.valueOf(m.get("name")));
        if (m.get("description") != null) fn.put("description", String.valueOf(m.get("description")));
        var schema = m.get("input_schema") instanceof Map<?, ?> s ? new LinkedHashMap<String, Object>((Map<String, Object>) s) : new LinkedHashMap<String, Object>(Map.of("type", "object"));
        schema.putIfAbsent("type", "object");
        schema.putIfAbsent("properties", Map.of());
        fn.put("parameters", schema);
        return Map.of("type", "function", "function", fn);
    }

    private static Map<String, Object> msg(String role, String content) {
        var m = new LinkedHashMap<String, Object>();
        m.put("role", role);
        m.put("content", content);
        return m;
    }

    private static String clip(String s, int n) {
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }
}
