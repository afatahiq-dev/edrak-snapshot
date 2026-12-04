package com.isc.edrak.solution;

import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.OriginSession;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/**
 * ADR-071 over MCP: the solution Labeeb proposes against a pain, beside the
 * pain it brought with {@code edrak.propose_pain}, and the solutions read back
 * by anyone cleared to read them.
 *
 * <p>A thin adapter, as {@code TransactionMcpTools} is: the caller is resolved
 * from the bearer token and every rule is the {@link SolutionRegister}'s, the
 * same one REST applies.
 */
@Component
public class SolutionMcpTools {

    public static final String TOOL_PROPOSE_SOLUTION = "edrak.propose_solution";
    public static final String TOOL_GET_SOLUTION = "edrak.get_solution";
    public static final String TOOL_RECALL_SOLUTIONS = "edrak.recall_solutions";

    /**
     * What a proposal put on the record, and what it is not.
     *
     * @param domainCode the pain's area, whose authority decides
     * @param next       what the agent says and does next
     */
    public record ProposalResult(String ref, long version, String state, String painRef, String domainCode,
                                 boolean created, boolean newVersion, String origin, BigDecimal confidence,
                                 String standing, String next) {
    }

    /** A solution with every version the caller may read, newest first. */
    public record SolutionDetail(SolutionViews.Solution current, List<SolutionViews.Solution> versions) {
    }

    public record SolutionRecall(List<SolutionViews.Summary> solutions, int returned, String note) {
    }

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SolutionMcpTools.class);

    private final SolutionRegister register;
    private final CallerIdentityResolver callerResolver;
    /** EdrakQi's insistence on the experience's missing facets (fix 3); absent, the answer is the proposal's alone. */
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.acquisition.FacetInsistence> insistence;

    public SolutionMcpTools(SolutionRegister register, CallerIdentityResolver callerResolver,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.acquisition.FacetInsistence>
                                    insistence) {
        this.register = register;
        this.callerResolver = callerResolver;
        this.insistence = insistence;
    }

    @McpTool(name = TOOL_PROPOSE_SOLUTION,
            description = """
                    Propose a solution to a pain: what would remove the pain a person met. For Labeeb, after \
                    edrak.propose_pain — bring the pain in the person's words first, then the solution you \
                    propose against that PAIN- id. Say what kind of answer it is (REMEDY of an existing \
                    experience, NEW_EXPERIENCE, or EXTENSION of one; REMEDY and EXTENSION name the experience), \
                    the solution in one or two sentences, how it removes the pain, its steps, the capabilities, \
                    services (SVC-) and transaction patterns (TXP-) it rests on, the outcome expected and whom it \
                    serves. At least one quote must be the person's words, found word for word (at least three \
                    words) in a person's turn of your own session: sync the turn first, never paraphrase.
                    \
                    A proposal is not truth: it is PROPOSED until a person with validate authority over the \
                    pain's area confirms it; agents never confirm. The PAIN-, EXP-, SVC- and TXP- named must \
                    exist, or nothing is recorded. The pain plus the title is the solution's identity: the same \
                    solution proposed again returns the one that stands, and a different wording becomes its next \
                    version once nothing is waiting. Never tell the person it is accepted. When the person \
                    corrected a wording of yours still waiting, send the correction (same pain and title) with \
                    supersedes {version, sourceQuotes}, quoting them: the pending version is withdrawn and this \
                    one proposed in one step, under the rules of edrak.withdraw_proposal.""")
    public ProposalResult proposeSolution(
            @McpToolParam(description = "The session id edrak.relationship_open gave you: the session the person "
                    + "spoke in. Their words are checked against its turns.", required = true) String sessionId,
            @McpToolParam(description = "The pain it answers, e.g. PAIN-00000007 (from edrak.propose_pain or "
                    + "edrak.recall_pains).", required = true) String painRef,
            @McpToolParam(description = "REMEDY (changes an existing experience), NEW_EXPERIENCE, or EXTENSION "
                    + "(adds to an existing one).", required = true) SolutionKind kind,
            @McpToolParam(description = "What the solution is called, e.g. \"Same-day payout to wallet\".",
                    required = true) String title,
            @McpToolParam(description = "The solution in one or two sentences.", required = true) String summary,
            @McpToolParam(description = "How it removes the pain.", required = true) String howItRemovesThePain,
            @McpToolParam(description = "The person's own words this rests on, verbatim from a person's turn of "
                    + "the session — never your summary. At least one.", required = true) List<String> quotes,
            @McpToolParam(description = "The experience the pain is felt in, or the one the solution remedies or "
                    + "extends, by EXP- id or code; required for REMEDY and EXTENSION.", required = false)
            String experienceRef,
            @McpToolParam(description = "What it does, in order, in words.", required = false) List<String> steps,
            @McpToolParam(description = "Capability registry ids it rests on, e.g. [\"cap.verify-identity\"].",
                    required = false) List<String> capabilityRefs,
            @McpToolParam(description = "Services it runs through, e.g. [\"SVC-00000003\"]; each must exist.",
                    required = false) List<String> serviceRefs,
            @McpToolParam(description = "Transaction patterns of how value changes hands in it, e.g. "
                    + "[\"TXP-00000002\"]; each must exist.", required = false) List<String> transactionPatternRefs,
            @McpToolParam(description = "What is expected once it is in place.", required = false)
            String expectedOutcome,
            @McpToolParam(description = "Whom it serves, in words, e.g. \"small shop owners paid by card\".",
                    required = false) String proposedFor,
            @McpToolParam(description = "The turns the words came from, e.g. [\"SES-00000012#t3\"].",
                    required = false) List<String> turns,
            @McpToolParam(description = "PUBLIC, INTERNAL, CONFIDENTIAL or RESTRICTED. Defaults to the pain's; "
                    + "never below it.", required = false) Classification classification,
            @McpToolParam(description = "The person corrected your pending wording: {version, sourceQuotes} — the "
                    + "version they corrected, and their words doing so, verbatim, from turns of this session "
                    + "synced after it. Withdraws it and proposes this one, both or neither.", required = false)
            com.isc.edrak.withdrawal.Supersedes supersedes) {
        var command = new ProposeSolutionCommand(painRef, experienceRef, kind, title, summary, howItRemovesThePain,
                steps, capabilityRefs, serviceRefs, transactionPatternRefs, expectedOutcome, proposedFor,
                classification, null, null, sessionId, new SolutionEvidence(quotes, turns));
        var p = OriginSession.in(sessionId, () -> register.propose(command, supersedes, callerResolver.current()));
        var next = ("Proposed as %s against %s, %s. A person with authority over %s confirms or rejects it; until "
                + "then it is your proposal, not ISC's. Tell the person it has been put forward, never that it is "
                + "accepted.").formatted(p.ref(), p.painRef(), p.state(), p.domainCode());
        next = insisting(next, sessionId, experienceRef, p.ref());
        return new ProposalResult(p.ref(), p.version(), p.state(), p.painRef(), p.domainCode(), p.created(),
                p.newVersion(), p.origin(), p.confidence(), SolutionViews.PROPOSAL_STANDING, next);
    }

    /**
     * {@code next}, and — when the solution names an experience — EdrakQi's
     * insistence on that experience's missing facets, as with
     * edrak.propose_pain: a solution cannot be manufactured on facets nothing
     * on the record stands behind. Raised into the session once per experience
     * version, so a pain and its solution in one session insist once. After
     * the proposal has committed, and never failing it.
     */
    private String insisting(String next, String sessionId, String experienceRef, String solutionRef) {
        var relay = insistence.getIfAvailable();
        if (relay == null || experienceRef == null || experienceRef.isBlank() || sessionId == null
                || sessionId.isBlank()) {
            return next;
        }
        try {
            var insisted = relay.insist(sessionId.strip(), experienceRef.strip(), callerResolver.current());
            return insisted == null ? next : next + " " + insisted.delegation();
        } catch (RuntimeException unread) {
            log.warn("{}: the missing facets of {} were not named: {}", solutionRef, experienceRef,
                    unread.getMessage());
            return next;
        }
    }

    @McpTool(name = TOOL_GET_SOLUTION,
            description = """
                    Read one solution by its SOL- id: the wording that stands (CONFIRMED, else the latest \
                    PROPOSED), with every version you may read, the pain it answers and the person's words it \
                    rests on. A PROPOSED wording is somebody's proposal, not ISC's knowledge; say so when you use \
                    it. A solution above your clearance reads as not found.""")
    public SolutionDetail getSolution(
            @McpToolParam(description = "Solution id, e.g. SOL-00000001.", required = true) String ref) {
        var caller = callerResolver.current();
        var current = SolutionViews.Solution.from(register.require(ref, caller));
        var versions = register.versions(ref, caller).stream().map(SolutionViews.Solution::from).toList();
        return new SolutionDetail(current, versions);
    }

    @McpTool(name = TOOL_RECALL_SOLUTIONS,
            description = """
                    List the solutions on the record, narrowed by the pain they answer, the experience, and words \
                    (in the title, summary or how it removes the pain): one per solution, its CONFIRMED wording \
                    else its PROPOSED one, confirmed first, with ids and states. For Labeeb before proposing one \
                    (refine what exists instead of naming it twice), and for anyone building against a pain. \
                    PROPOSED is not truth.""")
    public SolutionRecall recallSolutions(
            @McpToolParam(description = "Only solutions to this pain, e.g. PAIN-00000007.", required = false)
            String painRef,
            @McpToolParam(description = "Only solutions naming this experience (EXP- id or code).", required = false)
            String experienceRef,
            @McpToolParam(description = "Words to find in the title, summary or how it removes the pain.",
                    required = false) String text,
            @McpToolParam(description = "At most this many (default 50, at most 200).", required = false)
            Integer limit) {
        var found = register.recall(new SolutionRegister.Filter(painRef, experienceRef, text, limit),
                callerResolver.current()).stream().map(SolutionViews.Summary::from).toList();
        return new SolutionRecall(found, found.size(), "CONFIRMED is what a person with authority stands behind; "
                + "PROPOSED waits for one.");
    }
}
