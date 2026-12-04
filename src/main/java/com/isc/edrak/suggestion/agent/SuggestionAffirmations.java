package com.isc.edrak.suggestion.agent;

import com.isc.edrak.common.TextSimilarity;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.pain.PainObservations;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.suggestion.HelixSuggestionRegister;
import com.isc.edrak.suggestion.HelixSuggestionView;
import com.isc.edrak.suggestion.SuggestionKind;
import com.isc.edrak.suggestion.SuggestionOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * What an agent's proposal does with the Helix suggestion that inspired it
 * (owner, 18 October 2026: Helix's ideas stay suggestions; they reach the owner
 * only once a person confirms them in their own words).
 *
 * <ul>
 *   <li><strong>Cited, never confirmed.</strong> {@code inspiredBy: SUG-…} on
 *       {@code edrak.propose_pain}, {@code edrak.propose_experience},
 *       {@code edrak.propose_transaction_pattern} or
 *       {@code edrak.propose_knowledge} names a
 *       suggestion the caller may read; the proposal stands on the person's
 *       words, and the suggestion only gains an AFFIRMED outcome, counted once
 *       per person ({@link PainObservations#personOf}, the key
 *       {@code pain_observation} counts).</li>
 *   <li><strong>The echo guard.</strong> A person repeating the suggestion's
 *       own sentence back is not a person saying it: words equal to the
 *       suggestion's text after {@link CitationService#normalise} are refused
 *       ({@code SUGGESTION_ECHOED}).</li>
 *   <li><strong>A resemblance is a hint.</strong> {@link #resembling} names open
 *       PAIN suggestions whose words overlap a statement, lexically, so the agent
 *       can cite one; it never records anything on them.</li>
 * </ul>
 *
 * <p>The register is optional: where no {@link HelixSuggestionRegister} is
 * deployed, citing a suggestion is refused and nothing resembles anything.
 */
@Component
public class SuggestionAffirmations {

    private static final Logger log = LoggerFactory.getLogger(SuggestionAffirmations.class);

    /** The overlap at which a PAIN suggestion is named as resembling a statement (a hint only). */
    static final double RESEMBLES_AT = 0.3;
    static final int RESEMBLES_MAX = 3;

    private final ObjectProvider<HelixSuggestionRegister> register;
    private final PainObservations observations;

    public SuggestionAffirmations(ObjectProvider<HelixSuggestionRegister> register, PainObservations observations) {
        this.register = register;
        this.observations = observations;
    }

    /** Whether suggestions are deployed here at all. */
    public boolean available() {
        return register.getIfAvailable() != null;
    }

    /**
     * The suggestion an agent cites, checked before anything is written: it exists, the caller may read it,
     * and none of the person's words merely echo it.
     *
     * @return null when {@code inspiredBy} is blank
     */
    public HelixSuggestionView requireCitable(String inspiredBy, Collection<String> personsWords, CallerIdentity caller) {
        if (inspiredBy == null || inspiredBy.isBlank()) {
            return null;
        }
        var ref = inspiredBy.strip();
        if (!ref.startsWith("SUG-")) {
            throw new RefusedException("NOT_A_SUGGESTION", 422, "«" + ref + "» is not a Helix suggestion: inspiredBy "
                    + "names a SUG- reference from edrak.recall_suggestions.", "Send the SUG- reference, or leave "
                    + "inspiredBy out.");
        }
        var registry = register.getIfAvailable();
        if (registry == null) {
            throw new RefusedException("SUGGESTIONS_UNAVAILABLE", 422, "Helix suggestions are not deployed here, so "
                    + ref + " cannot be cited.", "Propose without inspiredBy.");
        }
        var suggestion = registry.require(ref, caller);
        for (var words : personsWords) {
            refuseEcho(words, suggestion);
        }
        return suggestion;
    }

    /** Words equal to the suggestion's own text, normalised, are the suggestion read back, not the person. */
    public static void refuseEcho(String words, HelixSuggestionView suggestion) {
        if (words == null || suggestion == null || suggestion.text() == null) {
            return;
        }
        var said = CitationService.normalise(words);
        if (!said.isEmpty() && said.equals(CitationService.normalise(suggestion.text()))) {
            throw new RefusedException("SUGGESTION_ECHOED", 422, "«" + clip(words) + "» is " + suggestion.ref()
                    + "'s own sentence, read back. A suggestion is Helix's, and agreeing to it is not saying it.",
                    "Ask the person in their own words what happens to them, and bring what they say.");
        }
    }

    /**
     * Records AFFIRMED on the suggestion: a person said it in their own words and {@code resultingRef} was
     * proposed from them. In the caller's transaction; the register publishes after commit.
     */
    public HelixSuggestionView affirm(HelixSuggestionView suggestion, AgentSession session, String personsWords,
                                      String turnRef, String resultingRef, CallerIdentity caller) {
        var person = observations.personOf(session, personsWords == null ? "" : personsWords);
        return register.getObject().recordOutcome(new HelixSuggestionRegister.RecordOutcome(suggestion.ref(),
                SuggestionOutcome.AFFIRMED, session.getPublicId(), turnRef, resultingRef, person.key()), caller);
    }

    /**
     * DECLINED or NOT_HEARD, for the person the session (and the turn's words, when given) names; and whether a row
     * was written — not when this conversation had already recorded the same answer.
     */
    public HelixSuggestionRegister.Recorded settle(String suggestionRef, SuggestionOutcome outcome,
                                                   AgentSession session, String turnRef, String turnText,
                                                   CallerIdentity caller) {
        if (outcome == SuggestionOutcome.AFFIRMED) {
            throw new IllegalArgumentException("AFFIRMED is recorded only by a proposal in the person's words.");
        }
        var person = observations.personOf(session, turnText == null ? "" : turnText);
        return register.getObject().record(new HelixSuggestionRegister.RecordOutcome(suggestionRef, outcome,
                session.getPublicId(), turnRef, null, person.key()), caller);
    }

    /** The open PAIN suggestions in the area whose words overlap the statement: a hint for the agent, closest first. */
    public List<String> resembling(String statement, String areaCode, CallerIdentity caller) {
        var registry = register.getIfAvailable();
        if (registry == null || statement == null || statement.isBlank()) {
            return List.of();
        }
        try {
            return registry.list(new HelixSuggestionRegister.Filter(areaCode, null, SuggestionKind.PAIN, null, 200),
                            caller).stream()
                    .map(s -> new Scored(s.ref(), TextSimilarity.jaccard(statement, s.text())))
                    .filter(s -> s.score() >= RESEMBLES_AT)
                    .sorted(Comparator.comparingDouble(Scored::score).reversed())
                    .limit(RESEMBLES_MAX).map(Scored::ref).toList();
        } catch (RuntimeException unread) {
            log.warn("The suggestions resembling a pain in {} were not read: {}", areaCode, unread.getMessage());
            return List.of();
        }
    }

    private record Scored(String ref, double score) {
    }

    private static String clip(String s) {
        return s.length() <= 80 ? s : s.substring(0, 80) + "…";
    }
}
