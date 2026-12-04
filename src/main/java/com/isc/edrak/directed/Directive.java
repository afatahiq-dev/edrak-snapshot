package com.isc.edrak.directed;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The directive of BAIP-001 §7.2: the next move, what it must achieve, what
 * grounds it and what the agent must not do. EdrakQi chooses it; the agent
 * gives it a voice (EOC-001 art. 4).
 *
 * <p>The event's sequence is the envelope's ({@code id:} on SSE), so it is not
 * repeated inside.
 *
 * @param directive  {@code DIR-<session number>-<n>}
 * @param objective  {@code OBJ-…@version}
 * @param inReplyTo  the expert's turn this answers, or null for the first
 * @param advances   the exit criteria this move serves (EOC-001 art. 3)
 * @param composer   who wrote it: {@code deterministic}, or {@code conversation-model} (ADR-056)
 * @param carries    what the move carries beyond what to say, written at the top level of the payload:
 *                   REVEAL's {@code reveal} (EdrakQi's reading, a map patch proposal), OFFER_TO_RECORD's
 *                   {@code offer} (what would be proposed, with the expert's quotes), and a fallback's
 *                   {@code composition} (why the composed directive was not used). Null for none.
 */
public record Directive(String directive, String session, String objective, String inReplyTo, Move move,
                        String goal, Say say, List<Map<String, Object>> grounding, List<String> advances,
                        Because because, String expiresAfter, Fallback fallback, boolean provisional,
                        String composer, Map<String, Object> carries) {

    public static final String EXPIRES_NEXT_EXPERT_TURN = "next expert turn";

    /**
     * What to say. {@code text} is exact wording (D-4: consent, withdrawal and
     * close); otherwise {@code intent} says what to achieve and the agent writes
     * the words inside the constraints.
     *
     * @param mustNot    constraints as a person reads them
     * @param mustNotSay literal phrases the guard checks for (EOC-001 art. 4, 12)
     * @param reminders  constraints the agent broke on its last turn, repeated (EOC-001 art. 14 (2))
     */
    public record Say(String text, String intent, List<String> mustInclude, List<String> mustNot,
                      List<String> mustNotSay, String register, int maxSentences, List<String> reminders) {

        public Say withRegister(String replaced) {
            return new Say(text, intent, mustInclude, mustNot, mustNotSay, replaced, maxSentences, reminders);
        }

        public Say withReminders(List<String> more) {
            var all = new ArrayList<>(reminders == null ? List.<String>of() : reminders);
            all.addAll(more);
            return new Say(text, intent, mustInclude, mustNot, mustNotSay, register, maxSentences, List.copyOf(all));
        }

        Map<String, Object> payload() {
            var out = new LinkedHashMap<String, Object>();
            if (text != null) {
                out.put("text", text);
            }
            if (intent != null) {
                out.put("intent", intent);
            }
            out.put("mustInclude", mustInclude == null ? List.of() : mustInclude);
            out.put("mustNot", mustNot == null ? List.of() : mustNot);
            out.put("mustNotSay", mustNotSay == null ? List.of() : mustNotSay);
            out.put("register", register);
            out.put("maxSentences", maxSentences);
            if (reminders != null && !reminders.isEmpty()) {
                out.put("reminders", reminders);
            }
            return out;
        }
    }

    /** Why: the rule that justifies the move and the objective gap it closes. A directive citing neither is a defect. */
    public record Because(String rule, String objectiveGap) {
    }

    /** What the agent voices if it declines with a reason from the closed list (§7.3). */
    public record Fallback(Move move, Say say) {
    }

    public Directive withSay(Say replaced) {
        return new Directive(directive, session, objective, inReplyTo, move, goal, replaced, grounding, advances,
                because, expiresAfter, fallback, provisional, composer, carries);
    }

    /** The same directive carrying one more top-level entry. */
    public Directive carrying(String key, Object value) {
        var more = new LinkedHashMap<String, Object>(carries == null ? Map.of() : carries);
        more.put(key, value);
        return new Directive(directive, session, objective, inReplyTo, move, goal, say, grounding, advances, because,
                expiresAfter, fallback, provisional, composer, more);
    }

    public Directive numbered(String id) {
        return new Directive(id, session, objective, inReplyTo, move, goal, say, grounding, advances, because,
                expiresAfter, fallback, provisional, composer, carries);
    }

    /** The payload of the {@code directive} event, exactly as the agent receives it. */
    public Map<String, Object> payload() {
        var out = new LinkedHashMap<String, Object>();
        out.put("directive", directive);
        out.put("session", session);
        out.put("objective", objective);
        out.put("inReplyTo", inReplyTo);
        out.put("move", move.name());
        out.put("goal", goal);
        out.put("say", say.payload());
        out.put("grounding", grounding == null ? List.of() : grounding);
        out.put("advances", advances == null ? List.of() : advances);
        out.put("because", Map.of("rule", because.rule(),
                "objectiveGap", because.objectiveGap() == null ? "" : because.objectiveGap()));
        out.put("expiresAfter", expiresAfter);
        if (fallback != null) {
            out.put("fallback", Map.of("move", fallback.move().name(), "say", fallback.say().payload()));
        }
        out.put("provisional", provisional);
        out.put("composer", composer);
        if (carries != null) {
            carries.forEach((k, v) -> {
                if (v != null && !out.containsKey(k)) {
                    out.put(k, v);
                }
            });
        }
        return out;
    }
}
