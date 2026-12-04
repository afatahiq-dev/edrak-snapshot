package com.isc.edrak.access;

import com.isc.edrak.access.AgentKeyService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.IssuedAgentClaims;

import java.time.Duration;
import java.util.List;

/** Development: EdrakQi is the issuer and mints a per-chat key, revoked on close. */
public class LocalKeyChatCredentials implements ChatAgentCredentials {

    private final AgentKeyService agentKeys;
    private final Duration ttl;

    public LocalKeyChatCredentials(AgentKeyService agentKeys, Duration ttl) {
        this.agentKeys = agentKeys;
        this.ttl = ttl;
    }

    @Override
    public Credential issue(String chatId, CallerIdentity caller, String purpose) {
        var agentId = "console-" + chatId;
        var issued = agentKeys.issue(new AgentKeyService.IssueCommand(
                agentId, caller.function(), caller.clearance(),
                List.of(CallerIdentity.SCOPE_READ, CallerIdentity.SCOPE_PROPOSE), ttl,
                purpose == null || purpose.isBlank() ? "Console chat opened by " + caller.subject() : purpose.strip(),
                new IssuedAgentClaims("HUMAN_MEDIATED_AGENT", "HUMAN", caller.subject(), null)), caller);
        return new Credential(issued.token(), agentId, issued.key().getSubject(), issued.key().getPublicId());
    }

    @Override
    public void revoke(Credential credential, String reason, CallerIdentity caller) {
        if (credential.keyPublicId() != null) {
            agentKeys.revoke(credential.keyPublicId(), reason, caller);
        }
    }

    @Override
    public String kind() {
        return "local-key";
    }
}
