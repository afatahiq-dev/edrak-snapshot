package com.isc.edrak.session.unrecorded;

import java.util.List;

/**
 * Words a person said in a conversation that carry something the record does not yet hold: a pain, a transaction
 * pattern, a solution or a piece of knowledge, said but never proposed (owner, 19 October 2026: EdrakQi stayed silent
 * in Nawaar's first session because the agent proposed nothing; it reacts to the turns themselves, so it drives even
 * when an agent forgets to propose).
 *
 * <p>EdrakQi never proposes these itself. It asks the agent holding the conversation to propose them with the
 * person's own words; the person, through the agent, decides, and a person confirms.
 *
 * @param sessionPublicId the conversation, {@code SES-…}
 * @param kind            what the words carry
 * @param quotes          the person's words, each an exact span of one of the conversation's HUMAN turns
 * @param gist            one line, in EdrakQi's words, saying what it heard (shown to the agent, never filed)
 * @param tool            the MCP tool the agent should propose it with, e.g. {@code edrak.propose_pain}
 * @param experienceRef   the experience the words sit in, {@code EXP-…}, when known; else {@code null}
 * @param domainCode      the area, when known; else {@code null}
 */
public record UnrecordedWords(String sessionPublicId, Kind kind, List<Quote> quotes, String gist, String tool,
                              String experienceRef, String domainCode) {

    public UnrecordedWords {
        quotes = quotes == null ? List.of() : List.copyOf(quotes);
    }

    public enum Kind { PAIN, TRANSACTION_PATTERN, SOLUTION, KNOWLEDGE }

    /** An exact span of a HUMAN turn: {@code text} is a substring of the turn {@code turnRef} names. */
    public record Quote(String turnRef, String text) {
    }
}
