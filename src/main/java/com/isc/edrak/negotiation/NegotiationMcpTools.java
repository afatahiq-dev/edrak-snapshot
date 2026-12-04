package com.isc.edrak.negotiation;

import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.OriginSession;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Fix 4 over MCP (ADR-074): the parties' side of a negotiation. Labeeb and
 * Nawaar read the round EdrakQi offered them, counter it, or agree to it.
 * Agent-facing: the console chat holds none of these (a person opens and
 * withdraws over REST, and decides what is agreed as an experience version).
 *
 * <p>A thin adapter, as {@code SolutionMcpTools} is: the caller is resolved
 * from the bearer token and every rule is the {@link NegotiationService}'s.
 */
@Component
public class NegotiationMcpTools {

    public static final String TOOL_GET = "edrak.get_negotiation";
    public static final String TOOL_COUNTER = "edrak.negotiation_counter";
    public static final String TOOL_AGREE = "edrak.negotiation_agree";

    /** What a counter did, and what to say next. */
    public record CounterResult(String ref, String state, int round, Integer revisedRound, int applied,
                                List<NegotiationRevision.Outcome> notApplied, String next) {
    }

    /** What an agreement did, and what to say next. */
    public record AgreeResult(String ref, String state, int round, boolean everyPartyAgreed, List<String> awaiting,
                              String proposedExperienceRef, Long proposedExperienceVersion, String next) {
    }

    private final NegotiationService service;
    private final CallerIdentityResolver callerResolver;

    public NegotiationMcpTools(NegotiationService service, CallerIdentityResolver callerResolver) {
        this.service = service;
        this.callerResolver = callerResolver;
    }

    @McpTool(name = TOOL_GET,
            description = """
                    Read a negotiation by its NEG- id: the candidate experience EdrakQi composed from the record \
                    and put to you (Labeeb for the people who met the pain, Nawaar for the domain), every round's \
                    draft with each ECD-001 facet filled or MISSING, what EdrakQi applied of each counter and what \
                    it did not and why, the parties' moves, and where it stands (OFFERED, COUNTERED, REVISED, \
                    AGREED, WITHDRAWN, EXPIRED). A draft is not truth: agreeing proposes, and a person with \
                    authority confirms or not.""")
    public NegotiationService.Detail getNegotiation(
            @McpToolParam(description = "Negotiation id, e.g. NEG-00000001 (from the OFFER event).", required = true)
            String negotiationRef) {
        return service.detail(negotiationRef, callerResolver.current());
    }

    @McpTool(name = TOOL_COUNTER,
            description = """
                    Counter the round EdrakQi offered you: name what should change and why. Each change has a \
                    target — a facet code (pain, outcome, personas, journey, capabilities, principles, \
                    business-model, money-flow, trust, dispute, cost-owners, data-consent, operations, feedback, \
                    boundaries, compliance), a list (solutions, services, transactionPatterns, capabilities, \
                    evidence), title or summary — and an action: FILL/REPLACE a facet with text citing a ref on \
                    the record, CLEAR it; ADD/REMOVE a ref in a list; REPLACE the title or summary. Labeeb counters \
                    for the people who met the pain: at least one quote, the person's words found word for word \
                    (at least three words) in a person's turn of your own session — sync the turn first, never \
                    paraphrase. EdrakQi revises at once, deterministically: it applies the changes that cite what \
                    stands on the record (or, for a facet's words, the person's quotes), says why it did not apply \
                    the rest, and offers the next round to every party. One answer per party per round.""")
    public CounterResult counter(
            @McpToolParam(description = "The NEG- id.", required = true) String negotiationRef,
            @McpToolParam(description = "The round you answer: the one offered to you (current).", required = true)
            int round,
            @McpToolParam(description = "What to change: target, action, ref (the public id added, removed or "
                    + "cited), text (for a facet, title or summary).", required = true)
            List<NegotiationRevision.Change> changes,
            @McpToolParam(description = "Why, in your words. At least one.", required = true) List<String> reasons,
            @McpToolParam(description = "The person's own words, verbatim from a person's turn of your session. "
                    + "Required from Labeeb; checked when given by anyone.", required = false) List<String> quotes,
            @McpToolParam(description = "The session id edrak.relationship_open gave you: the session you move "
                    + "from, whose turns the quotes are checked against.", required = true) String sessionId) {
        var c = OriginSession.in(sessionId, () -> service.counter(negotiationRef, round, changes, reasons, quotes,
                sessionId, callerResolver.current()));
        var n = c.negotiation();
        var next = c.revisedRound() == null
                ? n.publicId() + " is " + n.state() + ": " + n.endReason() + ". Nothing more is said in it."
                : ("Recorded. EdrakQi revised %s into round %d: %d change(s) applied, %d not (each with its reason). "
                + "The revised offer is on your session; read it, then agree or counter round %d.")
                .formatted(n.publicId(), c.revisedRound(), c.applied().size(), c.notApplied().size(), c.revisedRound());
        return new CounterResult(n.publicId(), n.state().name(), round, c.revisedRound(), c.applied().size(),
                c.notApplied(), next);
    }

    @McpTool(name = TOOL_AGREE,
            description = """
                    Agree to the round EdrakQi offered you, as it stands. When every party has agreed the same \
                    round, EdrakQi proposes the draft as an experience version — PROPOSED, origin SYSTEM, citing \
                    the NEG- — and a person with authority over the pain's area confirms it or not. Agreeing is \
                    not confirming, and no agent confirms: never tell anyone it is accepted. One answer per party \
                    per round.""")
    public AgreeResult agree(
            @McpToolParam(description = "The NEG- id.", required = true) String negotiationRef,
            @McpToolParam(description = "The round you agree to: the one offered to you (current).", required = true)
            int round,
            @McpToolParam(description = "The session id edrak.relationship_open gave you: the session you move "
                    + "from.", required = true) String sessionId) {
        var a = OriginSession.in(sessionId, () -> service.agree(negotiationRef, round, sessionId,
                callerResolver.current()));
        var n = a.negotiation();
        String next;
        if (!a.everyPartyAgreed()) {
            next = "Recorded. Waiting for the " + String.join(" and ", a.awaiting()).toLowerCase(java.util.Locale.ROOT)
                    + " party to agree round " + round + " or counter it.";
        } else if (n.proposedExperienceRef() != null) {
            next = ("Every party agreed. EdrakQi proposed it as %s version %d, PROPOSED. A person with authority "
                    + "over %s decides it; tell the person it has been put forward, never that it is accepted.")
                    .formatted(n.proposedExperienceRef(), n.proposedExperienceVersion(), n.domainCode());
        } else {
            next = "Every party agreed, but it could not yet be proposed as an experience version: "
                    + n.proposalRefused() + ". A person sees why on the negotiation.";
        }
        return new AgreeResult(n.publicId(), n.state().name(), round, a.everyPartyAgreed(), a.awaiting(),
                n.proposedExperienceRef(), n.proposedExperienceVersion(), next);
    }
}
