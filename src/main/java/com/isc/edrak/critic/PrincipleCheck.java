package com.isc.edrak.critic;

import java.util.List;

/**
 * One mechanically decidable test of one Constitution principle (section 13).
 *
 * <p>A check exists only where a principle's normative test can be decided from
 * canonical data. "Emotional Interaction" has no such test — deciding whether
 * communication supports reassurance is a judgement about language, and the
 * only honest thing Edrak can do is say the principle was not checked. A critic
 * that quietly skipped it would let an author read a clean report as approval.
 *
 * <p>Every check names the principle it enforces by the code section 13 gives
 * it. That link is not decoration: a finding has to be traceable back to a
 * confirmed, versioned principle with an owner, or it is Edrak's opinion rather
 * than the enterprise's standard (ADR-012).
 *
 * <p>A check runs only when its principle is confirmed. Retiring a principle
 * therefore stops it being enforced, which is what it means for the
 * Constitution to be governed data rather than code.
 */
public interface PrincipleCheck {

    /** The section 13 principle code this enforces, e.g. {@code identity-first}. */
    String principleCode();

    /**
     * What this check can conclude from the subject.
     *
     * <p>Returns findings rather than a verdict. Section 2's rule that no agent
     * writes corporate truth does not stop applying because the subject is a
     * design: the critic reports, and a person decides what follows.
     */
    List<CritiqueFindingDraft> check(CritiqueSubject subject);
}
