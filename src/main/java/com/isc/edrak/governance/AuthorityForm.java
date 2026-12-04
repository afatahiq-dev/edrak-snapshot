package com.isc.edrak.governance;

/**
 * Which of the three forms of authority a grant gives (ADR-095 §1, ADR-050
 * amendment 1).
 *
 * <p>Orthogonal to {@link AuthorityKind}. The kind says whether the holder may
 * confirm or owes answers; the form says what kind of question the authority
 * is over. Each form is granted, recorded and revoked on its own, and holding
 * one never implies another.
 *
 * <p>Phase 1 records the form and no authority check reads it: every check of
 * who may decide answers exactly what it answered before the column existed.
 * Who may decide changes only in Phase 3, per domain, after Architecture review
 * and the owner's go. One act reads it for how a decision takes effect, not for
 * whether it may be taken: a principle or vision statement confirmed under a
 * CONSTITUTIONAL grant is enacted, with a notice, and is not held to the
 * own-proposal rule (ADR-095 ruling 2, approved by the owner 2 November 2026).
 */
public enum AuthorityForm {

    /** What is true in a domain: knowledge, pains, broken experiences, components. */
    KNOWLEDGE,

    /** Whether a proposal may proceed, from one perspective (the authority map). */
    DECISION,

    /** Principles, vision, the authority map, delegations. The owner, under EOC-001. */
    CONSTITUTIONAL;

    /**
     * Whether ADR-095 says a grant of this form carries an end date. Knowledge
     * and decision grants do; constitutional authority is held under EOC-001
     * and does not lapse on a date. Phase 1 reports a missing end date and does
     * not refuse the grant.
     */
    public boolean requiresEndDate() {
        return this != CONSTITUTIONAL;
    }
}
