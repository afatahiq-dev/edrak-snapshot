package com.isc.edrak.console;

import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.TextBlockParam;
import com.anthropic.models.messages.ToolResultBlockParam;

import java.util.ArrayList;
import java.util.List;

/**
 * The context budget of a conversation: what the model is handed each turn.
 *
 * <p>Three mechanical rules, none of which changes what EdrakQi says:
 * <ol>
 *   <li><b>Finished thinking is not re-sent.</b> A turn's thinking blocks must
 *       stay while its tool loop runs; once the turn is over they are the
 *       largest thing in the history and the model never reads them again.</li>
 *   <li><b>A tool result is trimmed once the turn is over.</b> The model saw it
 *       whole when it mattered; what stays is enough to remember what was asked
 *       and what came back.</li>
 *   <li><b>The prefix is cached.</b> A cache breakpoint on the last message
 *       makes every later call read the whole history from the cache and pay
 *       for the delta only.</li>
 * </ol>
 * The fourth rule - folding the older part into a structured state - lives in
 * {@link ConsoleChatService}, because it needs the model.
 */
public final class ConversationContext {

    private ConversationContext() {
    }

    /** Rough token count of a message list, from its JSON size; used only to decide when to fold. */
    static int estimateTokens(List<MessageParam> history, com.fasterxml.jackson.databind.ObjectMapper sdkJson) {
        try {
            return estimateTokens(sdkJson.writeValueAsString(history));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return Integer.MAX_VALUE;
        }
    }

    /**
     * Roughly how many tokens a text is, in the language it is actually in.
     *
     * <p>Four characters to a token is an English rule, and EdrakQi's
     * conversations are mostly Arabic. Measured on a real console conversation
     * on 25 September: 68,173 characters of history, 78% Arabic, which the
     * model read as about 44,000 tokens — one token per 1.5 characters, not
     * four. Under the old rule that history was called 17,000 and never
     * reached the 40,000 budget, so it was never folded, and every round of
     * every later turn re-read all of it. The person waited twenty-two seconds
     * a round for an arithmetic mistake.
     *
     * <p>Deliberately generous on the dense side: an estimate that is too high
     * folds a little early, and an estimate that is too low never folds at all.
     */
    public static int estimateTokens(String text) {
        var latin = 0;
        var dense = 0;
        for (var i = 0; i < text.length(); i++) {
            if (text.charAt(i) < 128) {
                latin++;
            } else {
                dense++;
            }
        }
        return latin / 4 + (dense * 2) / 3;
    }

    /**
     * The note a trimmed result ends with. Every finished turn compacts the whole history, so a result already
     * trimmed (6,000 characters plus this note) was cut again on the next turn, and its note then counted only the
     * note it cut: "78 more characters" for an audience list that had lost most of its length (10 December 2026).
     */
    static final String TRIMMED = "\n… [trimmed after the turn: ";

    /** Rules 1 and 2, applied in place to a history whose current turn has finished. */
    static void compactFinishedTurn(List<MessageParam> history, int toolResultMaxChars) {
        for (var i = 0; i < history.size(); i++) {
            var m = history.get(i);
            var blocks = m.content().blockParams().orElse(null);
            if (blocks == null) {
                continue;
            }
            var out = new ArrayList<ContentBlockParam>(blocks.size());
            var changed = false;
            for (var b : blocks) {
                if (b.isThinking() || b.isRedactedThinking()) {
                    changed = true;
                    continue;
                }
                var result = b.toolResult().orElse(null);
                if (result != null) {
                    var text = result.content().flatMap(c -> c.string()).orElse(null);
                    // Trimmed once is trimmed for good: cut again, the note would count only the note it cut.
                    if (text != null && text.length() > toolResultMaxChars && !text.contains(TRIMMED)) {
                        out.add(ContentBlockParam.ofToolResult(result.toBuilder()
                                .content(ToolResultBlockParam.Content.ofString(text.substring(0, toolResultMaxChars)
                                        + TRIMMED + (text.length() - toolResultMaxChars)
                                        + " more characters; ask again if you need them]"))
                                .build()));
                        changed = true;
                        continue;
                    }
                }
                out.add(b);
            }
            if (changed) {
                if (out.isEmpty()) {
                    // An assistant message that was only thinking: keep the API's invariant of non-empty content.
                    out.add(ContentBlockParam.ofText(TextBlockParam.builder().text("(thought)").build()));
                }
                history.set(i, m.toBuilder().content(MessageParam.Content.ofBlockParams(out)).build());
            }
        }
    }

    /**
     * Rule 3: the same history with cache breakpoints - a copy, the stored history untouched.
     * Two breakpoints: on the last block (the delta written this call), and on the last block of the
     * previous completed turn. The second one matters after a long tool loop: the API looks back at
     * most twenty blocks from a breakpoint, so without it a turn of many tool rounds re-wrote the
     * whole history instead of reading it from the cache.
     */
    public static List<MessageParam> withCacheBreakpoint(List<MessageParam> history) {
        if (history.isEmpty()) {
            return history;
        }
        var copy = new ArrayList<>(history);
        var cache = CacheControlEphemeral.builder().ttl(CacheControlEphemeral.Ttl.TTL_1H).build();
        var lastIndex = copy.size() - 1;
        copy.set(lastIndex, marked(copy.get(lastIndex), cache));
        // The previous turn's end: the message before the most recent statement of the person.
        var statement = -1;
        for (var i = lastIndex; i >= 0; i--) {
            var m = copy.get(i);
            if (m.role().equals(MessageParam.Role.USER) && m.content().string().isPresent()) {
                statement = i;
                break;
            }
        }
        if (statement > 0 && statement - 1 < lastIndex) {
            copy.set(statement - 1, marked(copy.get(statement - 1), cache));
        }
        return copy;
    }

    /** The same message with a breakpoint on its last block, or itself when the tail cannot carry one. */
    private static MessageParam marked(MessageParam message, CacheControlEphemeral cache) {
        var text = message.content().string().orElse(null);
        if (text != null) {
            return message.toBuilder().content(MessageParam.Content.ofBlockParams(List.of(
                    ContentBlockParam.ofText(TextBlockParam.builder().text(text).cacheControl(cache).build())))).build();
        }
        var blocks = message.content().blockParams().orElse(List.of());
        if (blocks.isEmpty()) {
            return message;
        }
        var marked = new ArrayList<>(blocks);
        var tail = marked.get(marked.size() - 1);
        var result = tail.toolResult().orElse(null);
        var plain = tail.text().orElse(null);
        var use = tail.toolUse().orElse(null);
        if (result != null) {
            marked.set(marked.size() - 1, ContentBlockParam.ofToolResult(result.toBuilder().cacheControl(cache).build()));
        } else if (plain != null) {
            marked.set(marked.size() - 1, ContentBlockParam.ofText(plain.toBuilder().cacheControl(cache).build()));
        } else if (use != null) {
            marked.set(marked.size() - 1, ContentBlockParam.ofToolUse(use.toBuilder().cacheControl(cache).build()));
        } else {
            return message; // a thinking tail: leave it; the system block's breakpoint still holds
        }
        return message.toBuilder().content(MessageParam.Content.ofBlockParams(marked)).build();
    }
}
