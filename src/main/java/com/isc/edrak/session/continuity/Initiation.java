package com.isc.edrak.session.continuity;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

/**
 * One thing a person started in another conversation and left open (ADR-091): an item they put on the record, or a
 * conversation they held where nothing is filed yet. Only ever the person's own, within the ceiling of the session it
 * is told to; never another person's words, never who else spoke or who reviews it.
 *
 * @param kind          PAIN, EXPERIENCE, SOLUTION, TRANSACTION_PATTERN, OPPORTUNITY, or CONVERSATION (talked, nothing
 *                      filed)
 * @param ref           the item's id ({@code PAIN-…}, {@code EXP-…}, {@code SOL-…}, {@code TXP-…}, {@code OPP-…}), or
 *                      the conversation's {@code SES-…}
 * @param state         the item's standing (PROPOSED, CONFIRMED; an opportunity's CANDIDATE … BUILD_REQUESTED); a
 *                      conversation's is OPEN or CLOSED
 * @param area          the governed area (domain code) it is in, when it has one
 * @param title         what the item is called — the pain in the person's words, the experience's name — only when the
 *                      person brought it themselves; null otherwise
 * @param sessionRef    the conversation it was started in, when known
 * @param via           where that conversation was held: {@code CONSOLE}, or the agent it was held through
 * @param at            when it last moved; for a conversation, when it was opened
 * @param nextStep      what comes next on its line
 * @param painRef       the pain it stands on, when it is not a pain itself
 * @param experienceRef the experience it belongs to, when it is not one itself
 * @param turns         for a conversation: how many turns of the person's are on the record
 * @param firstWords    for a conversation: the start of the person's own first words in it, returned to them;
 *                      never anyone else's
 */
public record Initiation(String kind, String ref, String state,
                         @JsonProperty(required = false) String area,
                         @JsonProperty(required = false) String title,
                         @JsonProperty(required = false) String sessionRef,
                         @JsonProperty(required = false) String via,
                         Instant at, NextStep nextStep,
                         @JsonProperty(required = false) String painRef,
                         @JsonProperty(required = false) String experienceRef,
                         @JsonProperty(required = false) Integer turns,
                         @JsonProperty(required = false) String firstWords) {

    /**
     * The next step on an initiation's line.
     *
     * @param code  AWAIT_CONFIRMATION, PROPOSE_EXPERIENCE, PROPOSE_SOLUTION, PROPOSE_TRANSACTION_PATTERN, FILL_FACET,
     *              AWAIT_QUALIFICATION, AWAIT_OFFER, ANSWER_OFFER, AWAIT_BUILD or RESUME_CONVERSATION; read a code you
     *              do not know by its {@code say}
     * @param facet the facet it asks for (FILL_FACET, PROPOSE_TRANSACTION_PATTERN), when it is one
     * @param say   the step in a sentence, to the agent
     */
    public record NextStep(String code, @JsonProperty(required = false) String facet, String say) {
    }
}
