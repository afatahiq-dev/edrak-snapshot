package com.isc.edrak.solution;

/**
 * What kind of answer a solution is to its pain (ADR-071).
 *
 * <p>{@link #REMEDY} and {@link #EXTENSION} are of an existing experience and
 * name it ({@code experienceRef}); a {@link #NEW_EXPERIENCE} may name the
 * experience the pain is felt in, or none.
 */
public enum SolutionKind {
    /** Changes an existing experience so the pain is no longer met in it. */
    REMEDY,
    /** An experience that does not exist yet. */
    NEW_EXPERIENCE,
    /** Adds to an existing experience what it lacks. */
    EXTENSION;

    boolean needsExperience() {
        return this != NEW_EXPERIENCE;
    }
}
