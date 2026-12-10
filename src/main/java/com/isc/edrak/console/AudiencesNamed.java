package com.isc.edrak.console;

import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.ToolUseBlockParam;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The audiences a conversation has named, so each turn can be told how they stand now.
 *
 * <p>chat-a25e847b25-1, 10 December 2026: the chat proposed two audiences, the owner confirmed both on the Personas
 * page, and the chat went on saying they were unconfirmed. It had looked them up once, and that answer was cut
 * from its history after the turn; asked to "check again", it read its own earlier words instead of the record.
 * Whatever names an audience - a {@code PSN-} reference in what anyone wrote, the code an audience was proposed
 * with, the codes an experience was proposed for - is gathered here and read again on every turn.
 *
 * <p>Tool results are not read: a list of every audience the enterprise serves is not this conversation naming
 * them. Neither is the record EdrakQi appends to the person's words, which is EdrakQi's voice, not theirs.
 */
final class AudiencesNamed {

    /** Enough to cover a design's audiences; the most recently named are kept. */
    static final int KEPT = 12;
    private static final Pattern REF = Pattern.compile("\\bPSN-\\d{8}\\b");
    private static final Pattern CODE = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");
    /** Where the record EdrakQi appends to a person's words begins ({@code TurnContext.render}). */
    private static final String RECORD = "\n\n[What ISC h";

    private AudiencesNamed() {
    }

    /** References and codes, oldest first, the most recent {@link #KEPT}. */
    @SafeVarargs
    static List<String> in(Collection<MessageParam>... histories) {
        var named = new LinkedHashSet<String>();
        for (var history : histories) {
            for (var m : history) {
                m.content().string().ifPresent(text -> refs(spoken(text), named));
                for (var b : m.content().blockParams().orElse(List.of())) {
                    b.text().ifPresent(t -> refs(spoken(t.text()), named));
                    b.toolUse().ifPresent(use -> fromCall(use, named));
                }
            }
        }
        var all = new ArrayList<>(named);
        return all.size() > KEPT ? List.copyOf(all.subList(all.size() - KEPT, all.size())) : List.copyOf(all);
    }

    private static String spoken(String text) {
        if (text == null) {
            return "";
        }
        var at = text.indexOf(RECORD);
        return at < 0 ? text : text.substring(0, at);
    }

    private static void refs(String text, LinkedHashSet<String> named) {
        var m = REF.matcher(text);
        while (m.find()) {
            again(named, m.group());
        }
    }

    private static void fromCall(ToolUseBlockParam use, LinkedHashSet<String> named) {
        var input = inputOf(use);
        refs(String.valueOf(input), named);
        if (use.name() != null && use.name().endsWith("propose_persona")) {
            code(input.get("code"), named);
        }
        if (input.get("personaCodes") instanceof Collection<?> codes) {
            codes.forEach(c -> code(c, named));
        }
    }

    private static void code(Object value, LinkedHashSet<String> named) {
        if (value instanceof String s && s.length() <= 64 && CODE.matcher(s).matches()) {
            again(named, s);
        }
    }

    /** Named again moves it to the end, so the most recent survive the cut. */
    private static void again(LinkedHashSet<String> named, String ref) {
        named.remove(ref);
        named.add(ref);
    }

    private static Map<String, Object> inputOf(ToolUseBlockParam use) {
        var input = new LinkedHashMap<String, Object>();
        var fields = use._input().asObject()
                .or(() -> use._input().asKnown().map(known -> known._additionalProperties()))
                .orElse(Map.of());
        fields.forEach((k, v) -> {
            try {
                input.put(k, v.convert(Object.class));
            } catch (RuntimeException opaque) {
                input.put(k, String.valueOf(v));
            }
        });
        return input;
    }
}
