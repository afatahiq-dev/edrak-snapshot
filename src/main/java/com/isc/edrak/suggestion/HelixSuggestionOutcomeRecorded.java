package com.isc.edrak.suggestion;

/** A person's answer to a suggestion was recorded (published after commit). */
public record HelixSuggestionOutcomeRecorded(String ref, SuggestionOutcome outcome, String resultingRef,
                                             int affirmedBy, int declinedBy) {
}
