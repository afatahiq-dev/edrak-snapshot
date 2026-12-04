package com.isc.edrak.aspectauthority;

import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * ADR-068 over MCP: a capability confirms or refuses the readiness aspect in its own field. Session-free on purpose:
 * a capability holds no relationship session (ARP-001 still refuses CAPABILITY_AGENT sessions), and it acts with its
 * own credential. The rule is {@link AspectConfirmationService}'s, the same one REST applies.
 */
@Component
public class AspectMcpTools {

    public static final String TOOL_CONFIRM_ASPECT = "edrak.confirm_aspect";
    public static final String TOOL_REJECT_ASPECT = "edrak.reject_aspect";

    private final AspectConfirmationService service;
    private final CallerIdentityResolver callerResolver;

    public AspectMcpTools(AspectConfirmationService service, CallerIdentityResolver callerResolver) {
        this.service = service;
        this.callerResolver = callerResolver;
    }

    @McpTool(name = TOOL_CONFIRM_ASPECT,
            description = """
                    Confirm a proposed knowledge version as one readiness aspect of an experience (ADR-068): the \
                    commercial capability confirms the commercial aspect, finance the money, risk the risk. Allowed \
                    only for the authority the confirmed authority map names for that facet: a registered \
                    capability whose binding to the facet's capability class a person has confirmed, holding \
                    edrak.confirm-aspect, for knowledge within its classification ceiling — or, where no capability \
                    of the class is bound, a person of the map's fallback function. The version must be PROPOSED, \
                    filed against exactly that one facet (facet:<code>) and bound to the experience \
                    (experience:<ref>, or cited by it). Needs no relationship session. Refused with a sentence \
                    otherwise; the ordinary confirmation is unchanged.""")
    public AspectConfirmationService.AspectDecision confirmAspect(
            @McpToolParam(description = "Knowledge public id, e.g. KN-00000012.", required = true) String knowledgeRef,
            @McpToolParam(description = "The PROPOSED version number.", required = true) Long version,
            @McpToolParam(description = "The ECD-001 facet code it answers, e.g. money-flow.", required = true) String facet,
            @McpToolParam(description = "The experience whose aspect it is, e.g. EXP-00000010.", required = true) String experienceRef,
            @McpToolParam(description = "Why, in your words; recorded with the decision.", required = false) String note) {
        return service.confirm(command(knowledgeRef, version, facet, experienceRef, note), callerResolver.current());
    }

    @McpTool(name = TOOL_REJECT_ASPECT,
            description = """
                    Refuse a proposed knowledge version as one readiness aspect of an experience, with the reason \
                    (ADR-068). The same authority as edrak.confirm_aspect: a capability refuses only an aspect in its \
                    own field, and a fallback person only where no capability of the class is bound. A rejected \
                    version is terminal.""")
    public AspectConfirmationService.AspectDecision rejectAspect(
            @McpToolParam(description = "Knowledge public id, e.g. KN-00000012.", required = true) String knowledgeRef,
            @McpToolParam(description = "The PROPOSED version number.", required = true) Long version,
            @McpToolParam(description = "The ECD-001 facet code it answers, e.g. money-flow.", required = true) String facet,
            @McpToolParam(description = "The experience whose aspect it is, e.g. EXP-00000010.", required = true) String experienceRef,
            @McpToolParam(description = "Why it is refused. Required.", required = true) String note) {
        return service.reject(command(knowledgeRef, version, facet, experienceRef, note), callerResolver.current());
    }

    private static AspectConfirmationService.AspectDecisionCommand command(String knowledgeRef, Long version,
                                                                           String facet, String experienceRef,
                                                                           String note) {
        if (version == null) {
            throw new IllegalArgumentException("Name the version: a knowledge id alone does not say which proposal.");
        }
        return new AspectConfirmationService.AspectDecisionCommand(knowledgeRef, version, facet, experienceRef, note);
    }
}
