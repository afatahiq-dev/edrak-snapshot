package com.isc.edrak.suggestion;

/**
 * An outcome on a suggestion was put on the record from a conversation (published after commit), whether or not it
 * counted the person again: what the conversation's next move stands on changed. {@link HelixSuggestionOutcomeRecorded}
 * is the one Helix hears, once per person.
 *
 * @param recorded whether a row was written for this conversation; false when this conversation had already recorded
 *                 the same answer
 */
public record HelixSuggestionAnswered(String suggestionRef, String sessionPublicId, SuggestionOutcome outcome,
                                      boolean recorded) {
}
