package com.isc.edrak.governance;

import com.isc.edrak.security.CallerIdentity;

import java.util.Collection;
import java.util.Optional;

/**
 * The authority gate: who may turn a proposal into enterprise truth.
 *
 * <p>Section 2: "Authority beats similarity". No ranking signal, similarity
 * score or model confidence may substitute for this decision.
 */
public interface AuthorityService {

    /**
     * @return whether the caller may validate (confirm, reject, archive)
     *         knowledge covering every one of the given domain codes
     */
    boolean canValidate(CallerIdentity caller, Collection<String> domainCodes);

    /**
     * @return the authority level to stamp on a version validated by this
     *         caller; zero when the caller holds no authority
     */
    int authorityLevelOf(CallerIdentity caller);

    /**
     * Authority routing (section 8): the function that should decide a claim
     * covering these domains.
     *
     * <p>Returns empty when no single function covers all of them. That is not
     * a failure — it is the signal that a cross-domain claim needs a human to
     * choose an owner, which is what the assign-owner endpoint is for.
     */
    Optional<String> owningFunction(Collection<String> domainCodes);

    /**
     * Who owes an answer about these domains — the function holding a SUPPLY
     * grant over them (ADR: "EdrakQi should delegate Labeeb to collect answers
     * from authorized business entities", 3 October).
     *
     * <p>Distinct from {@link #owningFunction}, which says who may decide a
     * claim is true. This says who must speak. The same function may hold both,
     * and holding this one alone confers no right to confirm anything.
     *
     * <p>Returns empty when nobody has been made answerable for the domain yet.
     * That is not a failure and must not stop EdrakQi commissioning: the gap in
     * an experience is real whether or not a party has been named for it, and a
     * request that refused to open until the register was filled would be a
     * gate nobody could satisfy. The delegation says the addressee is unassigned
     * instead, which a validator can see and fix.
     */
    Optional<String> answersFor(Collection<String> domainCodes);

    /**
     * Whether the caller, a person, holds live CONFIRM authority of {@code form} over every one of {@code domainCodes}
     * (ADR-095 §1). Read by the one act that asks about form: the owner's constitutional enactment (ruling 2). An
     * implementation that records no forms holds none.
     */
    default boolean holdsForm(CallerIdentity caller, AuthorityForm form, Collection<String> domainCodes) {
        return false;
    }
}
