package com.isc.edrak.session;

import java.util.List;

/**
 * The mandatory agent identity envelope of ARP-001 §3.2, as presented by the
 * agent. Nothing in it is trusted on its own: {@link AgentSessionService}
 * verifies every claim against the credential the transport authenticated,
 * and refuses an envelope that claims more than the credential carries.
 *
 * @param tenantContext optional and opaque until the tenancy model is ruled (§14.1)
 */
public record AgentIdentityEnvelope(
        String agentId,
        AgentClass agentClass,
        String agentVersion,
        String organization,
        List<String> domainScope,
        List<String> functionalScope,
        ActingFor actingFor,
        List<String> authorityClaims,
        List<String> clearanceClaims,
        String tenantContext,
        String supportedProtocolVersion,
        SessionChannel callbackOrStreamChannel,
        boolean sessionResumeTokenSupported) {

    public record ActingFor(PrincipalType principalType, String principalId) {
    }
}
