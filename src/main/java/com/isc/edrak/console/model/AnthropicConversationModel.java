package com.isc.edrak.console.model;

import com.anthropic.client.AnthropicClient;
import com.anthropic.helpers.MessageAccumulator;
import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.ThinkingConfigAdaptive;
import com.isc.edrak.console.ConsoleChatService.ChatEvent;
import com.isc.edrak.console.ConversationContext;

import java.util.List;
import java.util.function.Consumer;

/** Claude over Anthropic's Messages API: adaptive thinking, effort, prompt caching on the prefix and the last block. */
public final class AnthropicConversationModel implements ConversationModel {

    private final AnthropicClient client;
    private final String model;
    private final boolean configured;

    public AnthropicConversationModel(AnthropicClient client, String model, boolean configured) {
        this.client = client;
        this.model = model;
        this.configured = configured;
    }

    @Override
    public String provider() {
        return "anthropic";
    }

    @Override
    public String modelName() {
        return model;
    }

    @Override
    public boolean configured() {
        return configured && client != null;
    }

    @Override
    public Message complete(Request request, Consumer<ChatEvent> emit) {
        var builder = MessageCreateParams.builder()
                .model(model)
                .maxTokens(request.maxTokens())
                // Stable prefix first — the instruction and the tool list never
                // change within a session — and the cache breakpoint on it ...
                // One hour, not five minutes: a business conversation pauses longer than that between turns,
                // and every pause past the TTL rewrote the whole prefix and history at 1.25x.
                .systemOfTextBlockParams(List.of(TextBlockParam.builder()
                        .text(request.system())
                        .cacheControl(CacheControlEphemeral.builder().ttl(CacheControlEphemeral.Ttl.TTL_1H).build())
                        .build()))
                // ... then the history with a breakpoint on its last block: the
                // whole prefix is read from the cache, the delta alone is paid for.
                .messages(ConversationContext.withCacheBreakpoint(request.history()));
        if (request.thinking()) {
            builder.thinking(ThinkingConfigAdaptive.builder().display(ThinkingConfigAdaptive.Display.SUMMARIZED).build())
                    .outputConfig(OutputConfig.builder().effort(effort(request.effort())).build());
        }
        request.tools().forEach(builder::addTool);
        var accumulator = MessageAccumulator.create();
        try (var stream = client.messages().createStreaming(builder.build())) {
            stream.stream().forEach(event -> {
                accumulator.accumulate(event);
                event.contentBlockDelta().ifPresent(delta -> {
                    delta.delta().text().ifPresent(t -> emit.accept(ChatEvent.of("delta", "text", t.text())));
                    delta.delta().thinking().ifPresent(t -> emit.accept(ChatEvent.of("thinking", "text", t.thinking())));
                });
            });
        }
        var message = accumulator.message();
        if (message.content().isEmpty()) {
            org.slf4j.LoggerFactory.getLogger(AnthropicConversationModel.class).warn("Anthropic answered with no content (stop {}): {}",
                    message.stopReason().map(Object::toString).orElse("?"), message.stopDetails().map(d -> d.category() + " — " + d.explanation()).orElse("no details"));
        }
        return message;
    }

    static OutputConfig.Effort effort(String effort) {
        return switch (effort == null ? "high" : effort.toLowerCase()) {
            case "low" -> OutputConfig.Effort.LOW;
            case "medium" -> OutputConfig.Effort.MEDIUM;
            case "xhigh" -> OutputConfig.Effort.XHIGH;
            case "max" -> OutputConfig.Effort.MAX;
            default -> OutputConfig.Effort.HIGH;
        };
    }
}
