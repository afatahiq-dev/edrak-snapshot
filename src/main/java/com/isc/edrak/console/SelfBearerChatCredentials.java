package com.isc.edrak.console;

import com.isc.edrak.access.ChatAgentCredentials;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * An agent in conversation with EdrakQi is already an agent: the tools the
 * conversation calls on EdrakQi's MCP are called under the agent's own
 * bearer — the one it presented — with nothing minted, nothing exchanged,
 * nothing to revoke. Must be read on the request thread, where the bearer
 * lives; when the bearer changes (an 8-hour token re-minted), the
 * conversation reconnects with the new one.
 */
public final class SelfBearerChatCredentials {

    private SelfBearerChatCredentials() {
    }

    public static ChatAgentCredentials.Credential current(CallerIdentity caller) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken token) || !caller.isAgent()) {
            throw new IllegalStateException("An agent conversation runs under the agent's own bearer; none is present.");
        }
        return new ChatAgentCredentials.Credential(token.getToken().getTokenValue(), caller.agentId(), caller.subject(), "self");
    }
}
