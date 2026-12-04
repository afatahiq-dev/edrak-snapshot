package com.isc.edrak.suggestion.agent;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionTurnRepository;
import com.isc.edrak.session.SpokenWords;
import com.isc.edrak.suggestion.HelixSuggestionRegister;
import com.isc.edrak.suggestion.HelixSuggestionView;
import com.isc.edrak.suggestion.SuggestionKind;
import com.isc.edrak.suggestion.SuggestionOutcome;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * Helix's suggestions as the agents use them (owner, 18 October 2026): Labeeb,
 * for a person who does not know which pain to name; Nawaar, for the areas an
 * expert may miss. Read them, ask openly, and say what came of it. Nothing
 * here proposes or confirms: AFFIRMED is only ever a proposal in the person's
 * own words citing the suggestion ({@link SuggestionAffirmations}); here an
 * agent may only say the person did not recognise it (DECLINED) or that nobody
 * answered to it (NOT_HEARD).
 */
@Service
public class SuggestionsForAgents {

    /** Said with every suggestion an agent reads: how to use it, in these words. */
    public static final String GUIDANCE = "Helix's suggestions, not anyone's words and not ISC's knowledge: ask "
            + "openly; never offer it as fact. Ask the person what happens to them, in their own words; when what "
            + "they say answers one, bring their words with edrak.propose_pain, edrak.propose_experience, "
            + "edrak.propose_transaction_pattern or edrak.propose_knowledge and inspiredBy: SUG-…. When they do not recognise it, or nobody "
            + "answers to it, say so with edrak.suggestion_outcome.";

    static final int DEFAULT_LIMIT = 10;
    static final int MAX_LIMIT = 50;

    /**
     * One suggestion as an agent reads it.
     *
     * @param seenIn     where Helix says it saw this, as given
     * @param affirmedBy distinct people who said it in their own words
     * @param declinedBy distinct people who did not recognise it
     * @param notHeardBy times it was raised and nobody answered to it
     */
    public record Suggestion(String ref, String kind, String areaCode, String experienceRef, String text,
                             String language, List<String> seenIn, String enrichmentRef, int affirmedBy,
                             int declinedBy, int notHeardBy, List<String> resultingRefs, String standing) {
    }

    public record SuggestionRecall(List<String> areas, int returned, List<Suggestion> suggestions, String guidance) {
    }

    /**
     * What came of recording an answer to a suggestion.
     *
     * @param recorded whether it was written now; false when this conversation had already recorded the same answer
     *                 (then {@code next} says so — until 24 October 2026 it said "Recorded" either way)
     */
    public record OutcomeRecorded(String ref, String outcome, int affirmedBy, int declinedBy, int notHeardBy,
                                  String next, boolean recorded) {
    }

    private final ObjectProvider<HelixSuggestionRegister> register;
    private final AgentSessionRepository sessions;
    private final AgentSessionTurnRepository turns;
    private final SpokenWords spokenWords;
    private final SuggestionAffirmations affirmations;

    public SuggestionsForAgents(ObjectProvider<HelixSuggestionRegister> register, AgentSessionRepository sessions,
                                AgentSessionTurnRepository turns, SpokenWords spokenWords,
                                SuggestionAffirmations affirmations) {
        this.register = register;
        this.sessions = sessions;
        this.turns = turns;
        this.spokenWords = spokenWords;
        this.affirmations = affirmations;
    }

    /**
     * The open suggestions, by area: the one named, else the session's own scope (when a session is named),
     * else every area. Filtered by the register's read rules for the caller.
     */
    @Transactional(readOnly = true)
    public SuggestionRecall recall(String sessionId, String domain, String experienceRef, String kind, String text,
                                   Integer limit, CallerIdentity caller) {
        var max = limit == null || limit < 1 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        var areas = new ArrayList<String>();
        if (domain != null && !domain.isBlank()) {
            areas.add(domain.strip().toLowerCase(Locale.ROOT));
        } else if (sessionId != null && !sessionId.isBlank()) {
            var session = sessions.findByPublicId(sessionId.strip()).orElse(null);
            if (session == null || session.getAgentId() == null || caller.agentId() == null
                    || !session.getAgentId().equalsIgnoreCase(caller.agentId())) {
                throw new RefusedException("NOT_YOUR_SESSION", 422, sessionId.strip() + " is not one of your "
                        + "sessions.", "Name your own session, or the area (domain) instead.");
            }
            areas.addAll(session.getDomainScope() == null ? List.of() : session.getDomainScope());
        }
        var registry = register.getIfAvailable();
        if (registry == null) {
            return new SuggestionRecall(List.copyOf(areas), 0, List.of(),
                    "Helix suggestions are not deployed here. " + GUIDANCE);
        }
        var suggestionKind = kindOf(kind);
        var ref = experienceRef == null || experienceRef.isBlank() ? null : experienceRef.strip();
        var words = text == null || text.isBlank() ? null : text.strip();
        var found = new LinkedHashMap<String, HelixSuggestionView>();
        for (var area : areas.isEmpty() ? java.util.Collections.<String>singletonList(null) : areas) {
            for (var s : registry.list(new HelixSuggestionRegister.Filter(area, ref, suggestionKind, words, max),
                    caller)) {
                found.putIfAbsent(s.ref(), s);
            }
        }
        var out = found.values().stream().limit(max).map(SuggestionsForAgents::asSuggestion).toList();
        return new SuggestionRecall(List.copyOf(areas), out.size(), out, GUIDANCE);
    }

    /**
     * DECLINED or NOT_HEARD from the caller's own session, counted once per person. AFFIRMED is refused here:
     * it is a proposal in the person's own words, citing the suggestion.
     */
    @Transactional
    public OutcomeRecorded outcome(String sessionId, String suggestionRef, String outcome, String turnRef,
                                   CallerIdentity caller) {
        var said = parseOutcome(outcome);
        var session = spokenWords.heldSession(sessionId, "An answer to a suggestion", caller);
        var registry = register.getIfAvailable();
        if (registry == null) {
            throw new RefusedException("SUGGESTIONS_UNAVAILABLE", 422, "Helix suggestions are not deployed here.",
                    "Nothing to record.");
        }
        if (suggestionRef == null || suggestionRef.isBlank()) {
            throw new IllegalArgumentException("Name the suggestion: its SUG- reference.");
        }
        var suggestion = registry.require(suggestionRef.strip(), caller);
        String turnText = null;
        var turn = turnRef == null || turnRef.isBlank() ? null : turnRef.strip();
        if (turn != null) {
            var row = turns.findBySessionIdAndTurnRef(session.getId(), turn).orElseThrow(() -> new RefusedException(
                    "UNKNOWN_TURN", 422, turn + " is not a turn of " + session.getPublicId() + ".",
                    "Sync the turn first, or leave turnRef out."));
            turnText = row.isStatement() ? row.getText() : null;
        }
        var settled = affirmations.settle(suggestion.ref(), said, session, turn, turnText, caller);
        var recorded = settled.view();
        // Truthful about what was written: SES-00001000 was told "Recorded" for a decline that wrote nothing.
        var opening = settled.recorded() ? "Recorded: "
                : "Already recorded in this conversation, so nothing new was written: ";
        var next = said == SuggestionOutcome.DECLINED
                ? opening + "the person did not recognise " + suggestion.ref() + ". Do not press it; ask what does "
                        + "happen to them, in their own words."
                : opening + suggestion.ref() + " was raised and nobody answered to it. Do not raise it again in "
                        + "this conversation.";
        return new OutcomeRecorded(recorded.ref(), said.name(), recorded.affirmedBy(), recorded.declinedBy(),
                recorded.notHeardBy(), next, settled.recorded());
    }

    static Suggestion asSuggestion(HelixSuggestionView s) {
        return new Suggestion(s.ref(), s.kind() == null ? null : s.kind().name(), s.areaCode(), s.experienceRef(),
                s.text(), s.language(), s.seenIn(), s.enrichmentRef(), s.affirmedBy(), s.declinedBy(),
                s.notHeardBy(), s.resultingRefs(), "a suggestion from Helix (an outside agent): ask openly; never "
                        + "offer it as fact");
    }

    private static SuggestionKind kindOf(String kind) {
        if (kind == null || kind.isBlank()) {
            return null;
        }
        try {
            return SuggestionKind.valueOf(kind.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            throw new IllegalArgumentException("\"" + kind + "\" is not a kind of suggestion: PAIN, EXPERIENCE, "
                    + "KNOWLEDGE or TRANSACTION_PATTERN.");
        }
    }

    private static SuggestionOutcome parseOutcome(String outcome) {
        SuggestionOutcome said;
        try {
            said = outcome == null ? null : SuggestionOutcome.valueOf(outcome.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            said = null;
        }
        if (said == SuggestionOutcome.AFFIRMED) {
            throw new RefusedException("AFFIRMED_ONLY_IN_THE_PERSONS_WORDS", 422, "A suggestion is affirmed only by "
                    + "a person saying it in their own words: bring those words with edrak.propose_pain, "
                    + "edrak.propose_experience, edrak.propose_transaction_pattern or edrak.propose_knowledge and "
                    + "inspiredBy, and the "
                    + "affirmation is recorded with them.",
                    "Propose the person's words, citing the suggestion.");
        }
        if (said == null) {
            throw new IllegalArgumentException("outcome is DECLINED (the person did not recognise it) or NOT_HEARD "
                    + "(nobody answered to it).");
        }
        return said;
    }
}
