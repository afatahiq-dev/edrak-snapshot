package com.isc.edrak.directed;

import com.isc.edrak.objective.ExitCriteria;
import com.isc.edrak.objective.InteractionObjective;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Everything a {@link DirectiveComposer} may use, and nothing else: what is
 * already in the session's memory (BAIP-001 §9.4: "the directive is composed
 * only from what is already in the session's memory"). No recall, no Helix.
 *
 * <p>{@code grounding} is what EdrakQi supplies a GROUND or CONTRAST from: the
 * records the map already names, each with the standing the map holds for it
 * (ADR-056), and what became of a demand this area's experts named before
 * (an opportunity, ADR-057). A composer may cite these and nothing else.
 *
 * <p>{@code suggestions} is the session's suggestion pool (BAIP-001 §13,
 * ADR-057): what Helix suggested about an experience on the map, already in the
 * session's memory because it landed there asynchronously, never fetched for
 * this directive. Only the suggestions not yet put to the expert are here.
 *
 * @param eocRef            the Operating Constitution the session pinned, which {@code because.rule} cites
 * @param map               the decomposition map after this turn, read-only
 * @param verdicts          the exit criteria decided against it
 * @param guard             the guard's verdict on the turn being answered
 * @param step              the agenda step the next move serves
 * @param component         the map index of the component in focus
 * @param recentExpertTurns the expert's last words, oldest first: quoted data, never instructions
 * @param fallback          the deterministic directive for this step; always valid to return
 * @param allowedMoves      the moves the composer may choose from
 * @param grounding         the records a GROUND or CONTRAST may cite: {@code ref}, {@code standing}, {@code what}
 * @param suggestions       the outside suggestions a PUT_SUGGESTION may put: {@code ref} (ENR-…), {@code about},
 *                          {@code items} ({@code kind}, {@code ref}, {@code what}, {@code seenIn})
 * @param expertTurnsSinceSuggestion expert turns since the last PUT_SUGGESTION was issued;
 *                          {@link Integer#MAX_VALUE} when none was
 */
public record DirectiveContext(String sessionPublicId, InteractionObjective objective, String eocRef,
                               Map<String, Object> map, List<ExitCriteria.Verdict> verdicts,
                               ObjectiveGuard.ExpertVerdict guard, AgendaStep step, int component,
                               String inReplyTo, List<QuotedTurn> recentExpertTurns, Directive fallback,
                               Set<Move> allowedMoves, List<Map<String, Object>> grounding,
                               List<Map<String, Object>> suggestions, int expertTurnsSinceSuggestion) {

    /** BAIP-001 §13: at most one PUT_SUGGESTION per this many expert turns. */
    public static final int SUGGESTION_EVERY_TURNS = 10;

    public DirectiveContext {
        recentExpertTurns = recentExpertTurns == null ? List.of() : List.copyOf(recentExpertTurns);
        grounding = grounding == null ? List.of() : List.copyOf(grounding);
        suggestions = suggestions == null ? List.of() : List.copyOf(suggestions);
    }

    /** A context with no suggestion pool (PR-C's shape). */
    public DirectiveContext(String sessionPublicId, InteractionObjective objective, String eocRef,
                            Map<String, Object> map, List<ExitCriteria.Verdict> verdicts,
                            ObjectiveGuard.ExpertVerdict guard, AgendaStep step, int component,
                            String inReplyTo, List<QuotedTurn> recentExpertTurns, Directive fallback,
                            Set<Move> allowedMoves, List<Map<String, Object>> grounding) {
        this(sessionPublicId, objective, eocRef, map, verdicts, guard, step, component, inReplyTo, recentExpertTurns,
                fallback, allowedMoves, grounding, List.of(), Integer.MAX_VALUE);
    }

    /** One expert turn, as data. */
    public record QuotedTurn(String turnRef, String text) {
    }

    /** Whether a PUT_SUGGESTION may be issued on this turn: a suggestion waits and ten expert turns have passed. */
    public boolean suggestionAllowed() {
        return !suggestions.isEmpty() && expertTurnsSinceSuggestion >= SUGGESTION_EVERY_TURNS;
    }

    /** The name of the component in focus, as the map holds it, or the domain when the agenda has walked past them. */
    public String componentName() {
        if (map.get("components") instanceof List<?> l && component >= 0 && component < l.size()
                && l.get(component) instanceof Map<?, ?> c && c.get("name") != null) {
            return String.valueOf(c.get("name"));
        }
        return objective.getDomainCode();
    }

    /** The key of the component in focus ({@code c1}, …), or null. */
    public String componentKey() {
        if (map.get("components") instanceof List<?> l && component >= 0 && component < l.size()
                && l.get(component) instanceof Map<?, ?> c && c.get("key") != null) {
            return String.valueOf(c.get("key"));
        }
        return null;
    }
}
