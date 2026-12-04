package com.isc.edrak.session.unrecorded;

import java.util.List;
import java.util.function.Predicate;

/**
 * Finds what a conversation's people said that the record does not yet hold ({@link UnrecordedWords}). It reads the
 * session's HUMAN turns not yet looked at, leaves out what a proposal from the session already cites, and returns
 * only quotes that are exact spans of those turns. It proposes nothing and never sends anything itself.
 */
public interface UnrecordedWordsFinder {

    /** The unrecorded words in the session's turns since it last looked; empty when there is nothing new. */
    List<UnrecordedWords> find(String sessionPublicId);

    /**
     * The same, leaving out quotes EdrakQi already asked the agent about: {@code alreadyPrompted} is the prompt's own
     * ledger (its intervention dedup), asked of each quote; a finding left with no quote is not returned.
     */
    default List<UnrecordedWords> find(String sessionPublicId, Predicate<UnrecordedWords.Quote> alreadyPrompted) {
        return find(sessionPublicId).stream()
                .map(w -> new UnrecordedWords(w.sessionPublicId(), w.kind(),
                        w.quotes().stream().filter(alreadyPrompted.negate()).toList(), w.gist(), w.tool(),
                        w.experienceRef(), w.domainCode()))
                .filter(w -> !w.quotes().isEmpty()).toList();
    }

    /**
     * Everything the conversation's people said that is still unrecorded, from its first turn, without moving how far
     * {@link #find} has looked: the last chance before the seal, for a session going CLOSING ("these were said and
     * never proposed"). Quotes already prompted are still returned unless {@code alreadyPrompted} leaves them out.
     */
    default List<UnrecordedWords> findAll(String sessionPublicId, Predicate<UnrecordedWords.Quote> alreadyPrompted) {
        return find(sessionPublicId, alreadyPrompted);
    }
}
