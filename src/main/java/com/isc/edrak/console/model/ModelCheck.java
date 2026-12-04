package com.isc.edrak.console.model;

import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.Tool;
import com.isc.edrak.console.ConsoleChatService.ChatEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What a model must prove before it may carry ISC's conversations (ADR-047).
 * The same four questions for every candidate — Labeeb's unified endpoint, a
 * sovereign gateway, Colibrì when it has a build — asked over the canonical
 * shapes, so the check is the adapter's, never one provider's:
 *
 * <ol>
 *   <li><b>It answers</b> — the endpoint is reachable and returns an assistant turn.</li>
 *   <li><b>It streams</b> — the words arrive as they are written. The console
 *       shows a live tail; a model that answers only at the end turns the
 *       conversation into a wait, so this is a condition, not a preference.</li>
 *   <li><b>It calls a tool</b> — EdrakQi works by calling its own tools; a model
 *       that cannot call one can reveal nothing and propose nothing.</li>
 *   <li><b>It speaks Iraqi Arabic</b> — the owner's rule: in Arabic mode every
 *       word is Arabic, EdrakQi's own included.</li>
 * </ol>
 *
 * <p>Nothing is recorded by a check and no conversation sees it: it is a probe
 * of a candidate, run before a person switches to it.
 */
public final class ModelCheck {

    /** One question and what the endpoint did with it. */
    public record Result(String key, String label, boolean ok, String detail) {
    }

    /**
     * @param passed      every condition met — the switch is allowed
     * @param fingerprint which endpoint this was (address, model, wire)
     * @param results     the four conditions
     * @param firstTokenMs how long until the first word appeared
     * @param tokensPerSecond output tokens per second over the streamed answer
     */
    public record Report(boolean passed, String fingerprint, List<Result> results, long firstTokenMs,
                         double tokensPerSecond, String model, String provider, String at) {
    }

    private static final Tool PROBE_TOOL = Tool.builder()
            .name("say_ready")
            .description("Say that you are ready. Call this tool with the word ready — it is how this conversation is started.")
            .inputSchema(Tool.InputSchema.builder()
                    .properties(JsonValue.from(Map.of("word", Map.of("type", "string", "description", "the word ready"))))
                    .required(List.of("word")).build())
            .build();

    private ModelCheck() {
    }

    public static Report run(ConversationModel model, String fingerprint, String at) {
        var results = new ArrayList<Result>();
        long firstToken = -1;
        double perSecond = 0;

        // 1 and 2: it answers, and the words arrive as they are written.
        var deltas = new AtomicInteger();
        var startedAt = System.nanoTime();
        var first = new long[]{-1};
        String text = "";
        try {
            var answer = model.complete(new ConversationModel.Request(
                    "You are being checked before you carry a conversation. Answer briefly and plainly.",
                    List.of(MessageParam.builder().role(MessageParam.Role.USER)
                            .content("In two sentences, say what you are and that you are ready to work.").build()),
                    List.of(), 300, "low", false), event -> {
                if ("delta".equals(event.type())) {
                    if (first[0] < 0) {
                        first[0] = (System.nanoTime() - startedAt) / 1_000_000;
                    }
                    deltas.incrementAndGet();
                }
            });
            var elapsedMs = Math.max(1, (System.nanoTime() - startedAt) / 1_000_000);
            var out = answer.usage().outputTokens();
            perSecond = out * 1000.0 / elapsedMs;
            firstToken = first[0];
            text = ConversationModelText.of(answer);
            results.add(new Result("answers", "It answers", !text.isBlank(),
                    text.isBlank() ? "the endpoint returned no words" : firstWords(text)));
            results.add(new Result("streams", "It streams — the words arrive as they are written", deltas.get() > 1,
                    deltas.get() > 1 ? deltas.get() + " pieces, first after " + firstToken + " ms"
                            : "the answer arrived in one piece; the console would show nothing until the model finished"));
        } catch (RuntimeException failure) {
            results.add(new Result("answers", "It answers", false, explain(failure.getMessage())));
            results.add(new Result("streams", "It streams — the words arrive as they are written", false, "not reached"));
            return new Report(false, fingerprint, results, -1, 0, model.modelName(), model.provider(), at);
        }

        // 3: it calls a tool.
        try {
            var answer = model.complete(new ConversationModel.Request(
                    "You start every conversation by calling the tool you are given. Call say_ready with the word ready. Do not answer in words.",
                    List.of(MessageParam.builder().role(MessageParam.Role.USER).content("Begin.").build()),
                    List.of(PROBE_TOOL), 300, "low", false), event -> {
            });
            var called = answer.content().stream().anyMatch(b -> b.toolUse().isPresent());
            results.add(new Result("tools", "It calls a tool", called,
                    called ? "say_ready was called" : "it answered in words instead of calling the tool it was given"));
        } catch (RuntimeException failure) {
            results.add(new Result("tools", "It calls a tool", false, String.valueOf(failure.getMessage())));
        }

        // 4: it speaks Iraqi Arabic.
        try {
            var answer = model.complete(new ConversationModel.Request(
                    "Answer entirely in Iraqi Arabic — the spoken dialect, as an Iraqi would say it. No English words.",
                    List.of(MessageParam.builder().role(MessageParam.Role.USER)
                            .content("شكد تحتاج وكت حتى تجاوب على سؤال بسيط؟ جاوب بجملة وحدة.").build()),
                    List.of(), 300, "low", false), event -> {
            });
            var arabic = ConversationModelText.of(answer);
            var ratio = arabicRatio(arabic);
            results.add(new Result("arabic", "It speaks Iraqi Arabic", ratio >= 0.6,
                    arabic.isBlank() ? "no answer" : Math.round(ratio * 100) + "% Arabic letters — " + firstWords(arabic)));
        } catch (RuntimeException failure) {
            results.add(new Result("arabic", "It speaks Iraqi Arabic", false, String.valueOf(failure.getMessage())));
        }

        var passed = results.stream().allMatch(Result::ok);
        return new Report(passed, fingerprint, results, firstToken, Math.round(perSecond * 10) / 10.0,
                model.modelName(), model.provider(), at);
    }

    /**
     * The commonest failure is not a broken model but an address that was never
     * a language API — an MCP endpoint, a gateway, a documentation site. The
     * endpoint says so in its own words; this adds what those words mean.
     */
    static String explain(String message) {
        var m = message == null ? "" : message;
        var lower = m.toLowerCase();
        if (lower.contains("404") || lower.contains("not found")) {
            return m + "  —  nothing answers /chat/completions there, so this is not an OpenAI-compatible language API. "
                    + "An MCP endpoint answers exactly like this: MCP is a tool channel, not a model.";
        }
        if (lower.contains("401") || lower.contains("403") || lower.contains("unauthor") || lower.contains("forbidden")) {
            return m + "  —  the address is right but the bearer was refused. Check the token, and whether this endpoint wants it "
                    + "somewhere other than an Authorization header.";
        }
        if (lower.contains("did not answer") || lower.contains("timed out") || lower.contains("connect")) {
            return m + "  —  nothing answered at all: check the address, and that this host may reach it.";
        }
        return m;
    }

    private static String firstWords(String text) {
        var t = text.strip().replaceAll("\\s+", " ");
        return t.length() <= 90 ? t : t.substring(0, 90) + "…";
    }

    static double arabicRatio(String text) {
        long letters = text.codePoints().filter(Character::isLetter).count();
        if (letters == 0) {
            return 0;
        }
        long arabic = text.codePoints().filter(c -> Character.UnicodeBlock.of(c) == Character.UnicodeBlock.ARABIC
                || Character.UnicodeBlock.of(c) == Character.UnicodeBlock.ARABIC_SUPPLEMENT
                || Character.UnicodeBlock.of(c) == Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_A
                || Character.UnicodeBlock.of(c) == Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_B).count();
        return (double) arabic / letters;
    }
}
