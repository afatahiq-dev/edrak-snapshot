package com.isc.edrak.security;

import com.isc.edrak.common.Classification;

import java.util.Set;

/**
 * The authenticated caller, normalised from the JWT.
 *
 * @param subject        stable principal identifier
 * @param actorType      human, agent or system
 * @param agentId        registered agent identity, present when actorType is AGENT
 * @param function       owning business function, e.g. COMPLIANCE
 * @param clearance      highest data classification this caller may read
 * @param scopes         granted OAuth2 scopes
 */
public record CallerIdentity(
        String subject,
        ActorType actorType,
        String agentId,
        String function,
        Classification clearance,
        Set<String> scopes) {

    public static final String SCOPE_READ = "edrak.read";
    public static final String SCOPE_PROPOSE = "edrak.propose";
    public static final String SCOPE_VALIDATE = "edrak.validate";
    /**
     * ADR-068: a registered capability confirms or rejects the readiness aspect
     * in its own field, and nothing else. Issued to capability clients instead
     * of {@link #SCOPE_VALIDATE}, which a capability never holds.
     */
    public static final String SCOPE_CONFIRM_ASPECT = "edrak.confirm-aspect";

    public boolean isAgent() {
        return actorType == ActorType.AGENT;
    }

    public boolean hasScope(String scope) {
        return scopes.contains(scope);
    }

    /** Section 17: no knowledge is exposed outside the caller's authorization. */
    /**
     * Whether this caller may inspect work that is not yet institutional truth.
     *
     * <p>Reading a proposal is not reading knowledge: it is looking at what a
     * colleague is in the middle of, before anyone has decided whether the
     * enterprise agrees. The people entitled to that are the ones who take part
     * in it — whoever may propose, and whoever may confirm. A caller holding
     * only {@code edrak.read} is asking the enterprise what it knows, and the
     * answer to that question does not include drafts.
     *
     * <p>Clearance still applies on top of this. This decides whether a caller
     * may see proposals at all; classification decides which ones.
     */
    public boolean mayReadProposals() {
        return hasScope(SCOPE_PROPOSE) || hasScope(SCOPE_VALIDATE);
    }

    public boolean mayRead(Classification classification) {
        return clearance.isAtLeastAsSensitiveAs(classification);
    }

    public static CallerIdentity system(String subject) {
        return new CallerIdentity(subject, ActorType.SYSTEM, null, "PLATFORM",
                Classification.RESTRICTED, Set.of(SCOPE_READ, SCOPE_PROPOSE, SCOPE_VALIDATE));
    }
}
