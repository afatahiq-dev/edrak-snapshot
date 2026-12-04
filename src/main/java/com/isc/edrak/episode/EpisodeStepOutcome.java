package com.isc.edrak.episode;

/**
 * What became of one step of an observed run.
 *
 * <p>Deliberately not {@link EpisodeStatus}. A run and a step of a run end in
 * different ways: a step can be skipped, which a run cannot, and a run can end
 * PARTIAL, which says something about the whole composition rather than about
 * any one step of it. Reusing one enum for both would have forced a lie at
 * each end.
 */
public enum EpisodeStepOutcome {

    /**
     * The run got here, and nothing further is claimed.
     *
     * <p>The honest minimum, and the reason this enum has five members rather
     * than four. A runtime that knows a step was entered but cannot say how it
     * resolved — it is still running, or the trace ends there — would
     * otherwise have to choose between success and failure, and a guess in the
     * evidence base is worse than a gap in it.
     */
    REACHED,

    /** The step did what it undertook to do. */
    SUCCEEDED,

    /** The step broke. Something the system owed did not happen. */
    FAILED,

    /**
     * The person stopped here. Nothing broke, and that is the point — the same
     * distinction {@link EpisodeStatus#ABANDONED} draws, at the resolution
     * that says where.
     */
    ABANDONED,

    /**
     * Reached and deliberately not run: a branch that did not apply, work
     * already done. Distinct from never reaching the step at all, which is
     * recorded by there being no row.
     */
    SKIPPED;

    /** Whether this is a step the run got past. */
    public boolean isSuccess() {
        return this == SUCCEEDED;
    }

    /**
     * Whether the run stopped here, as far as this record says.
     *
     * <p>Not a judgement about the step: a failed step that was retried and
     * then succeeded produces two records, and only the counts read together
     * say what happened.
     */
    public boolean isStop() {
        return this == FAILED || this == ABANDONED;
    }
}
