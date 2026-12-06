package com.isc.edrak.session;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;

/**
 * The rule that a person's words are the person's (ADR-069), in one place:
 * the words must be found, word for word (at least three words, after
 * {@link CitationService#normalise}), in a person's statement turn of a
 * session the calling agent holds. {@code edrak.propose_pain} has applied it
 * since fix 2; {@code edrak.propose_experience} applies it when it names the
 * Helix suggestion that inspired it ({@code inspiredBy: SUG-…}), because an
 * agreement with a suggestion is only worth recording in the person's own words.
 */
@Component
public class SpokenWords {

    public static final int MINIMUM_WORDS = 3;

    private final AgentSessionRepository sessions;
    private final AgentSessionTurnRepository turns;

    public SpokenWords(AgentSessionRepository sessions, AgentSessionTurnRepository turns) {
        this.sessions = sessions;
        this.turns = turns;
    }

    /**
     * The caller's own session, or a refusal: {@code SESSION_REQUIRED} when none is named,
     * {@code QUOTE_NOT_FROM_YOUR_SESSIONS} when it is not the calling agent's.
     *
     * @param what what is being brought, for the refusal ("A pain", "An experience inspired by a suggestion")
     */
    public AgentSession heldSession(String sessionId, String what, CallerIdentity caller) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new RefusedException("SESSION_REQUIRED", 422, what + " is brought from the session the person "
                    + "said it in: send the sessionId edrak.relationship_open gave you.", "Send sessionId.");
        }
        var session = sessions.findByPublicId(sessionId.strip()).orElse(null);
        if (session == null || session.getAgentId() == null || caller.agentId() == null
                || !session.getAgentId().equalsIgnoreCase(caller.agentId())) {
            throw new RefusedException("QUOTE_NOT_FROM_YOUR_SESSIONS", 422, sessionId.strip() + " is not one of "
                    + "your sessions; a person's words come from the sessions you hold with them.",
                    "Bring it from your own session with the person.");
        }
        return session;
    }

    /** The person's statement turns of the session, normalised: what every quote is looked for in. */
    public List<String> spoken(AgentSession session) {
        return statementsOf(turns.findBySessionIdOrderBySequenceAsc(session.getId()));
    }

    /** The statements among these turns, normalised: the one reading of "what the person said" (C-08). */
    public static List<String> statementsOf(List<AgentSessionTurn> turns) {
        return turns.stream().filter(AgentSessionTurn::isStatement).map(AgentSessionTurn::getText)
                .filter(t -> t != null && !t.isBlank()).map(CitationService::normalise).toList();
    }

    /**
     * C-08 at a confirmation: when the session named by its public id is the proposer's own (the subject that opened
     * it brought the words), whether they are found there, word for word, in a person's turn. Empty when they are, or when
     * the session is not the proposer's (nothing an agent claimed of a person); otherwise why not.
     */
    public java.util.Optional<String> notSpokenIn(String sessionPublicId, String proposedBy, String words) {
        var session = sessionPublicId == null ? null : sessions.findByPublicId(sessionPublicId.strip()).orElse(null);
        // The proposer is the session's own caller: the subject that opened it is the one that brought the words.
        if (session == null || proposedBy == null || !proposedBy.equals(session.getSubject())) {
            return java.util.Optional.empty();
        }
        try {
            requireSpoken(words, spoken(session), session.getPublicId());
            return java.util.Optional.empty();
        } catch (RefusedException notFound) {
            return java.util.Optional.of(notFound.getMessage());
        }
    }

    /** Every one of {@code words} is the person's, word for word, or {@code QUOTE_NOT_THE_PERSONS}. */
    public void requireSpoken(AgentSession session, Collection<String> words) {
        var spoken = spoken(session);
        for (var w : words) {
            requireSpoken(w, spoken, session.getPublicId());
        }
    }

    /** One quote against turns already read and normalised. */
    public static void requireSpoken(String words, List<String> spoken, String sessionRef) {
        var needle = CitationService.normalise(words);
        if (needle.split(" ").length < MINIMUM_WORDS || spoken.stream().noneMatch(t -> t.contains(needle))) {
            throw new RefusedException("QUOTE_NOT_THE_PERSONS", 422, "«" + clip(words) + "» is not found, word for "
                    + "word, in a person's turn of " + sessionRef + " (at least three words). Quote the person "
                    + "exactly as they spoke, from that session, and sync the turn first.",
                    "Quote the person verbatim; never paraphrase or translate.");
        }
    }

    private static String clip(String s) {
        return s.length() <= 80 ? s : s.substring(0, 80) + "…";
    }
}
