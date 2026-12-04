package com.isc.edrak.episode;

/**
 * How an observed run ended (section 6.1).
 *
 * <p>{@code ABANDONED} is listed separately from {@code FAILED} because it is
 * the most informative outcome an experience has and the easiest to lose.
 * Nothing broke; the person stopped. A model with only success and failure
 * records that as a failure of the system, which sends everyone looking in the
 * wrong place.
 */
public enum EpisodeStatus {

    /** The experience reached its success condition. */
    SUCCEEDED,

    /** Something broke. The system did not do what it undertook to do. */
    FAILED,

    /** The person stopped. Nothing broke, and that is the point. */
    ABANDONED,

    /** It ended somewhere in between — some outcomes reached, not all. */
    PARTIAL;

    /** Whether this run reached what the experience set out to achieve. */
    public boolean isSuccess() {
        return this == SUCCEEDED;
    }
}
