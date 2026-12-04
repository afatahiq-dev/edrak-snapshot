package com.isc.edrak.access;

import com.isc.edrak.security.CallerIdentity;

/**
 * Where the console chat's <em>agent</em> credential comes from. The chat is
 * a human-mediated agent: it speaks to EdrakQi's own MCP tools under an agent
 * identity that names the person it acts for, with read and propose and
 * never validate (ARP-001 §7.5).
 *
 * <p>Two sources, one per issuer. Where EdrakQi is the issuer (the local
 * symmetric signer, development only) it mints a per-chat key and revokes it
 * on close. Where the enterprise IdP is the issuer — every deployed
 * environment — EdrakQi must not mint anything (ADR-035); the chat instead
 * <b>exchanges the person's own bearer</b> for a chat-agent token the IdP
 * issues (RFC 8693), whose claims — {@code agent_id}, {@code agent_class},
 * {@code acting_for}, {@code function}, {@code clearance}, {@code scope} —
 * come from the IdP's mapping and nowhere else.
 */
public interface ChatAgentCredentials {

    /**
     * @param token          the bearer the chat's MCP client presents
     * @param agentId        the agent identity the credential carries — the envelope must name the same
     * @param subject        the credential's subject, for the record
     * @param keyPublicId    the local key's public id, or null when the IdP issued the token
     */
    record Credential(String token, String agentId, String subject, String keyPublicId) {
    }

    Credential issue(String chatId, CallerIdentity caller, String purpose);

    void revoke(Credential credential, String reason, CallerIdentity caller);

    /** How this source is described in the chat's status, e.g. {@code local-key} or {@code idp-token-exchange}. */
    String kind();
}
