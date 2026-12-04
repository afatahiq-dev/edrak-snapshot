package com.isc.edrak.suggestion;

/**
 * The words a proposal withdrawn into the suggestion register is rejected
 * with (V100; {@link LegacyHelixProposalRetirement}), the same on a pain and
 * an experience, so the review history says where it went.
 */
public final class SuggestionMove {

    private SuggestionMove() {
    }

    /** How every such reason begins: what tells a move apart from a person's rejection on the record. */
    public static final String PREFIX = "Moved to Helix suggestions as ";

    public static String reason(String suggestionRef) {
        return PREFIX + suggestionRef + " (owner, 18 Oct 2026)";
    }
}
