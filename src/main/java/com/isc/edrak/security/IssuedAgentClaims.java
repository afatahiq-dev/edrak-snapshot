package com.isc.edrak.security;

import java.util.List;

/**
 * The relationship claims a credential may carry (ARP-001 v1.1 §3.2, ruling
 * 6): issued by the identity provider in production, by EdrakQi's own key
 * issuer in the local profile — never asserted by the agent. Absent claims
 * are {@code null}: the envelope then says what the credential does not,
 * and only what the credential says is enforced against the envelope.
 *
 * @param agentClass     BUSINESS_AGENT · ENTERPRISE_AGENT · CAPABILITY_AGENT · HUMAN_MEDIATED_AGENT
 * @param actingForType  HUMAN · TEAM · SYSTEM · NONE
 * @param actingForId    the one principal this credential was issued to act for, where it names one
 * @param tenant         opaque until the tenancy model is ruled (§14.1)
 * @param authorizedPrincipals
 *        whom the actor <em>may</em> represent — eligibility, not a choice
 *        already made. Architecture's ruling of 1 October separates three
 *        questions that a single {@code acting_for} claim collapses into one:
 *        who are you, whom may you represent, and for whom are you acting in
 *        this session. A consultant serving two businesses is the ordinary
 *        case, so the credential carries the set and the session fixes one
 *        member of it. Empty when the identity provider says nothing, and
 *        then nothing is enforced from it.
 */
public record IssuedAgentClaims(String agentClass, String actingForType, String actingForId, String tenant,
                                List<String> authorizedPrincipals) {

    public static final String CLAIM_AGENT_CLASS = "agent_class";
    public static final String CLAIM_ACTING_FOR_TYPE = "acting_for_type";
    public static final String CLAIM_ACTING_FOR = "acting_for";
    public static final String CLAIM_TENANT = "tenant";
    /** The set an actor may act for; the session chooses one of them. */
    public static final String CLAIM_AUTHORIZED_PRINCIPALS = "authorized_principals";

    public static final IssuedAgentClaims NONE = new IssuedAgentClaims(null, null, null, null, List.of());

    public IssuedAgentClaims {
        authorizedPrincipals = authorizedPrincipals == null ? List.of() : List.copyOf(authorizedPrincipals);
    }

    /** The shape every caller used before eligibility could be a set. */
    public IssuedAgentClaims(String agentClass, String actingForType, String actingForId, String tenant) {
        this(agentClass, actingForType, actingForId, tenant, List.of());
    }

    public boolean isEmpty() {
        return agentClass == null && actingForType == null && actingForId == null && tenant == null
                && authorizedPrincipals.isEmpty();
    }

    /**
     * Whether the actor may act for this principal at all. Unknown
     * eligibility permits nothing and refuses nothing.
     *
     * <p>Asked of {@link #principals()} rather than of the set alone, so that
     * the two answer the same question the same way. They did not: the set
     * falls back to the single principal a credential was issued for, and
     * this did not, so a credential naming one principal would have passed
     * for any principal at all. An older exact-match check happened to cover
     * it, which is luck rather than design, and luck does not survive the
     * next caller.
     */
    public boolean mayActFor(String principal) {
        var mine = principals();
        return mine.isEmpty() || (principal != null && mine.contains(principal));
    }

    /**
     * Whom this credential may represent: the set where the provider gives
     * one, otherwise the single principal it was issued to act for.
     */
    public List<String> principals() {
        if (!authorizedPrincipals.isEmpty()) {
            return authorizedPrincipals;
        }
        return actingForId == null || actingForId.isBlank() ? List.of() : List.of(actingForId);
    }
}
