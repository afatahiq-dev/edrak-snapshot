package com.isc.edrak.opportunity;

import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * ADR-089 over MCP: the builder records its customer's take-up of an offered opportunity, or the decline. A thin
 * adapter, as the other tool classes are: the caller is resolved from the bearer token and every rule is
 * {@link OpportunityService}'s, the same as over REST ({@code POST /api/v1/opportunities/{ref}/take-up|decline}):
 * only the agent the opportunity was offered to, with its propose scope, and the customer's words verbatim from that
 * agent's own sessions. Agent-facing only; the console chat does not hold them.
 */
@Component
public class OpportunityMcpTools {

    public static final String TOOL_TAKE_UP = "edrak.take_up_opportunity";
    public static final String TOOL_DECLINE = "edrak.decline_opportunity";

    /** Where the opportunity stands after the act, and what follows. */
    public record OpportunityAnswer(String ref, String state, String experience, Map<String, Object> takeUp,
                                    String declineReason, String next) {
    }

    /** One of the customer's quotes, as the tool takes it. */
    public record Quote(
            @McpToolParam(description = "The session it was said in: one of your own, SES-…") String session,
            @McpToolParam(description = "The turn's reference in that session, when you have it.", required = false)
            String turnRef,
            @McpToolParam(description = "The customer's words, verbatim, at least three words.") String text) {
    }

    private static List<OpportunityService.CustomerQuote> quotes(List<Quote> quotes) {
        return quotes == null ? null : quotes.stream().map(q -> q == null ? null
                : new OpportunityService.CustomerQuote(q.session(), q.turnRef(), q.text())).toList();
    }

    private final OpportunityService opportunities;
    private final CallerIdentityResolver callerResolver;

    public OpportunityMcpTools(OpportunityService opportunities, CallerIdentityResolver callerResolver) {
        this.opportunities = opportunities;
        this.callerResolver = callerResolver;
    }

    @McpTool(name = TOOL_TAKE_UP,
            description = """
                    Record that a customer wants to run or use an opportunity EdrakQi offered you (OPP-…, from an \
                    OPPORTUNITY_OFFERED intervention). Only the agent it was offered to records it, with its propose \
                    scope (else RECORDED_BY_THE_BUILDER), and only while it is OFFERED. Say what the customer wants \
                    it for in your words (reason), and quote the customer verbatim from a person's turn of one of \
                    your own customer sessions — never a directed session with an expert (else \
                    QUOTE_NOT_THE_CUSTOMERS or QUOTE_FROM_A_DIRECTED_SESSION); sync the turn first. The take-up is \
                    kept as a proposal a person decides. Once taken up, EdrakQi hands the experience to the builder \
                    when its constitutional gate passes (or a person does), as a BUILD_REQUEST intervention.""")
    public OpportunityAnswer takeUp(
            @McpToolParam(description = "The opportunity, OPP-…", required = true) String opportunityRef,
            @McpToolParam(description = "What the customer wants it for, in your words.", required = true) String reason,
            @McpToolParam(description = "The customer quoted verbatim (at least three words each): [{session, "
                    + "turnRef?, text}], from turns of your own sessions with them.", required = true)
            List<Quote> quotes,
            @McpToolParam(description = "Who the customer is, by their part (e.g. a micro-merchant); never their "
                    + "name or number.", required = false) String customer) {
        var o = opportunities.takeUp(opportunityRef, reason, customer, quotes(quotes), callerResolver.current());
        return new OpportunityAnswer(o.publicId(), o.state().name(), o.experiencePublicId() + "@" + o.experienceVersion(),
                o.takeUp(), null, "Taken up. The experience is handed to you as a BUILD_REQUEST once EdrakQi's gate "
                + "passes or a person hands it over; acknowledge it, then report BUILDING and BUILT with "
                + "edrak.report_build.");
    }

    @McpTool(name = TOOL_DECLINE,
            description = """
                    Record that an opportunity offered to you is declined: the customer, or you, said no. Only the \
                    agent it was offered to, with its propose scope, while it is OFFERED or TAKEN_UP. The reason is \
                    required and is kept for the objective's owner; quote the customer verbatim from your own \
                    session when they said it (optional).""")
    public OpportunityAnswer decline(
            @McpToolParam(description = "The opportunity, OPP-…", required = true) String opportunityRef,
            @McpToolParam(description = "Why, in your words; the customer's go in quotes.", required = true) String reason,
            @McpToolParam(description = "The customer quoted verbatim: [{session, turnRef?, text}], from your own "
                    + "sessions.", required = false)
            List<Quote> quotes) {
        var o = opportunities.decline(opportunityRef, reason, quotes(quotes), callerResolver.current());
        return new OpportunityAnswer(o.publicId(), o.state().name(), o.experiencePublicId() + "@" + o.experienceVersion(),
                o.takeUp(), o.declineReason(), "Declined; the reason is kept for the objective's owner.");
    }
}
