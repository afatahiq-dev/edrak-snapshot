package com.isc.edrak.chain;

import java.util.List;

/**
 * One part of the record that adds links to an experience's manufacturing chain (ADR-100 part D). A Spring bean; the
 * chain asks every one, in {@code @Order}, and merges what they give.
 *
 * <p>The parts of ADR-100 built beside this one add theirs at integration, each as a bean of its own: challenge
 * assessments (A, {@link ChainLink#CHALLENGE_ASSESSMENT}, CHA-), pain revisions and reaffirmations (B,
 * {@link ChainLink#PAIN_REAFFIRMATION}, PRA-; a revision may be written as a {@link ChainLink#PAIN_VERSION} link, and
 * two contributors' links of the same kind, ref, version, session and turn are merged, their causes joined), design
 * alternatives (C, {@link ChainLink#DESIGN_ALTERNATIVE}, DAL-). A blueprint's provenance takes the links of those three
 * kinds whenever a contributor gives them.
 *
 * <p>A contributor reads; it never writes, and it never throws for a record it does not hold: no link is an empty list.
 * Its summaries are codes and states, never anyone's words and never a person's name ({@link ChainLink#safe} folds
 * whatever it is given to that shape).
 */
public interface ManufacturingChainContributor {

    /** The links this part of the record holds for the subject, in any order. */
    List<ChainLink> links(ChainSubject subject);

    /**
     * Whether a cause the chain met is on this part of the record ({@code CHA-00000003}, {@code PRA-…@2}): asked only
     * of a cause no link of the chain is and the record's common tables do not hold. False by default.
     */
    default boolean resolves(String cause) {
        return false;
    }
}
