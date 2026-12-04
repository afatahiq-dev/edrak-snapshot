package com.isc.edrak.recall;

import com.isc.edrak.governance.LifecycleState;

import java.time.LocalDate;
import java.util.List;

/**
 * The interpreted query (specification section 11, step 2), reported back to
 * the caller in the response so the answer can be judged against what was
 * actually understood (section 11.2, {@code interpretedIntent}).
 *
 * @param normalizedQuestion the question with noise removed
 * @param terms              significant terms, used for lexical search and for
 *                           explaining why something ranked where it did
 * @param domains            domains in scope, from the caller or inferred
 * @param states             lifecycle states in scope
 * @param asOf               the date the answer must hold on
 * @param temporalIntent     whether the caller asked about now or about a past date
 * @param interpreter        which implementation produced this, for provenance
 */
public record RecallIntent(
        String normalizedQuestion,
        List<String> terms,
        List<String> domains,
        List<LifecycleState> states,
        LocalDate asOf,
        TemporalIntent temporalIntent,
        String interpreter) {

    public RecallIntent {
        terms = terms == null ? List.of() : List.copyOf(terms);
        domains = domains == null ? List.of() : List.copyOf(domains);
        states = states == null ? List.of(LifecycleState.CONFIRMED) : List.copyOf(states);
    }

    public enum TemporalIntent {
        /** What is true now: the default (section 6.2). */
        CURRENT,
        /** What was true on a stated date. */
        AS_OF,
        /** The caller explicitly asked to see superseded versions too. */
        HISTORICAL
    }
}
