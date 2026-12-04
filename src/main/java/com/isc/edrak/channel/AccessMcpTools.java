package com.isc.edrak.channel;

import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.OriginSession;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * Access to EdrakQi asked for over MCP (ADR-049 amendment 2, decisions 7 and 8): Labeeb or Nawaar asks for the person
 * it talks to, from its own session, and once a person at ISC has granted it, fetches the single-use activation link
 * to send to that person. A thin adapter: every rule is {@link AccessRequests}'s, and nothing here grants anything.
 */
@Component
public class AccessMcpTools {

    public static final String TOOL_REQUEST_ACCESS = "edrak.request_access";
    public static final String TOOL_GET_ACCESS_LINK = "edrak.get_access_link";

    private final AccessRequests requests;
    private final CallerIdentityResolver callerResolver;

    public AccessMcpTools(AccessRequests requests, CallerIdentityResolver callerResolver) {
        this.requests = requests;
        this.callerResolver = callerResolver;
    }

    @McpTool(name = TOOL_REQUEST_ACCESS,
            description = """
                    Ask for access to EdrakQi for the person you are talking to, when they should have it and have \
                    none: they would read their own conversations and work in the console as themselves. Call it \
                    from your session with that person, with your own identifier of them (userId), never their phone \
                    number. A person at \
                    ISC decides; you never grant access. ALREADY_HAS_ACCESS: your identifier of them is already linked \
                    to an account and nothing is created. PROPOSED: asked, with its ACR- reference; asking again for \
                    the same identifier answers the same request. If it is granted, an ACCESS_GRANTED event arrives in this \
                    session with the requestId and the username, and no link: then call edrak.get_access_link from \
                    this session with that requestId to receive the single-use activation link, and send it to that \
                    person only, on the channel the request came from, and to no one else. Never send a password, \
                    and never ask the person for one: they choose it themselves on that page. NOT_ENABLED: this \
                    deployment does not link channels.""")
    public AccessRequests.Requested requestAccess(
            @McpToolParam(description = "The session id edrak.relationship_open gave you: the conversation with the "
                    + "person. You are told there when access is granted.", required = true)
            String sessionId,
            @McpToolParam(description = "WHATSAPP, the only channel EdrakQi links.", required = true)
            String channel,
            @McpToolParam(description = "Your own stable, opaque identifier of the person (the id you keep for them, "
                    + "such as a UUID), never their phone number: the same one you send as speakerUserId. EdrakQi "
                    + "keeps only a keyed hash of it, scoped to you.", required = true)
            String userId,
            @McpToolParam(description = "The person's name as they call themselves, for the person at ISC who "
                    + "decides.", required = true)
            String displayName,
            @McpToolParam(description = "Why they should have access, in a sentence: what they would do in EdrakQi.",
                    required = false)
            String reason) {

        return OriginSession.in(sessionId, () -> requests.request(callerResolver.current(), sessionId, channel, userId,
                displayName, reason));
    }

    @McpTool(name = TOOL_GET_ACCESS_LINK,
            description = """
                    Receive the single-use activation link for access a person at ISC granted (after an \
                    ACCESS_GRANTED event), to send to that person only. Only the agent that asked, from the session \
                    it asked in, for a grant not yet activated. Each call gives a new link (activationLinkSecret, \
                    with expiresAt) and voids the one before, so call it when you are about to send it, and send the \
                    latest only. The link is never written to the conversation: do not repeat it in a turn you sync. \
                    Never send a password: the person chooses theirs on that page.""")
    public AccessRequests.AccessLink getAccessLink(
            @McpToolParam(description = "The session the request was made from (the one the ACCESS_GRANTED event "
                    + "arrived in).", required = true)
            String sessionId,
            @McpToolParam(description = "The ACR- reference from edrak.request_access or the ACCESS_GRANTED event.",
                    required = true)
            String requestId) {

        return OriginSession.in(sessionId, () -> requests.issueLink(callerResolver.current(), sessionId, requestId));
    }
}
