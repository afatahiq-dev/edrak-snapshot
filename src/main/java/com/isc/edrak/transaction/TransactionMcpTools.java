package com.isc.edrak.transaction;

import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.OriginSession;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/**
 * ADR-070 over MCP: transaction patterns and services, proposed by the agents
 * that break a domain down and read back by anyone cleared to read them.
 *
 * <p>A thin adapter, as {@code EdrakMcpTools} is: the caller is resolved from
 * the bearer token and every rule is the register's, the same one REST
 * applies. The origin follows the caller (AGENT for an agent, PERSON for a
 * person); an outside agent's suggestion (Helix) arrives through the
 * enrichment path, never through these tools.
 */
@Component
public class TransactionMcpTools {

    public static final String TOOL_PROPOSE_TRANSACTION_PATTERN = "edrak.propose_transaction_pattern";
    public static final String TOOL_GET_TRANSACTION_PATTERN = "edrak.get_transaction_pattern";
    public static final String TOOL_RECALL_TRANSACTION_PATTERNS = "edrak.recall_transaction_patterns";
    public static final String TOOL_PROPOSE_SERVICE = "edrak.propose_service";
    public static final String TOOL_GET_SERVICE = "edrak.get_service";

    /** What a proposal put on the record, and what it is not. */
    /**
     * @param capabilityWarnings ADR-086, on a service: each capability reference the register does not hold, or holds
     *                           without a person behind it, and how to fix it (a register id, or the declared gap
     *                           {@code gap.<short-name>}); left out when there is none
     */
    public record ProposalResult(String ref, long version, String state, boolean created, boolean newVersion,
                                 String origin, BigDecimal confidence, String standing,
                                 @com.fasterxml.jackson.annotation.JsonInclude(
                                         com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                                 List<String> capabilityWarnings) {

        public ProposalResult(String ref, long version, String state, boolean created, boolean newVersion,
                              String origin, BigDecimal confidence, String standing) {
            this(ref, version, state, created, newVersion, origin, confidence, standing, null);
        }
    }

    /** A pattern with every version the caller may read, newest first. */
    public record PatternDetail(TransactionViews.Pattern current, List<TransactionViews.Pattern> versions) {
    }

    public record PatternRecall(List<TransactionViews.PatternSummary> patterns, int returned, String note) {
    }

    public record ServiceDetail(TransactionViews.Service current, List<TransactionViews.Service> versions) {
    }

    private final TransactionPatternRegister patterns;
    private final ServiceRegister services;
    private final CallerIdentityResolver callerResolver;
    /** A pattern citing a Helix suggestion ({@code inspiredBy}); its rule is the suggestion package's. */
    private final org.springframework.beans.factory.ObjectProvider<
            com.isc.edrak.suggestion.agent.TransactionPatternInspiredBy> inspired;

    /** ADR-107 B: an answer to a kernel request (KRQ-) is made through it. */
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.composition.KernelRequests> kernelRequests;

    public TransactionMcpTools(TransactionPatternRegister patterns, ServiceRegister services,
                               CallerIdentityResolver callerResolver,
                               org.springframework.beans.factory.ObjectProvider<
                                       com.isc.edrak.suggestion.agent.TransactionPatternInspiredBy> inspired) {
        this.inspired = inspired;
        this.patterns = patterns;
        this.services = services;
        this.callerResolver = callerResolver;
    }

    /** The tool as it was before ADR-107's answers, for callers in code. */
    public ProposalResult proposeTransactionPattern(String name, String summary, List<String> domainCodes,
            List<TransactionShape.Party> parties, List<TransactionShape.Exchange> exchanges,
            List<TransactionShape.Step> steps, String moneyFlow, String settlement, List<String> trustRules,
            List<String> disputeRules, List<TransactionShape.RiskCarrier> riskCarriers, List<String> seenIn,
            List<String> experienceRefs, List<String> serviceRefs, List<String> sourceQuotes, List<String> turns,
            Classification classification, String sessionId, String inspiredBy,
            com.isc.edrak.withdrawal.Supersedes supersedes) {
        return proposeTransactionPattern(name, summary, domainCodes, parties, exchanges, steps, moneyFlow, settlement,
                trustRules, disputeRules, riskCarriers, seenIn, experienceRefs, serviceRefs, sourceQuotes, turns,
                classification, sessionId, inspiredBy, supersedes, null, null);
    }

    @McpTool(name = TOOL_PROPOSE_TRANSACTION_PATTERN,
            description = """
                    Propose a transaction pattern: how value changes hands in an experience — who takes part, \
                    who gives what to whom and when, the ordered steps (ORDER, OFFER, ACCEPT, PAY, HOLD, DELIVER, \
                    VERIFY, RELEASE, REFUND, DISPUTE, SETTLE, OTHER), where the money goes, how it settles, what \
                    makes the parties trust each other, how a dispute ends and who carries which risk. ISC's \
                    owner calls these the real value of breaking a domain down (ADR-069). For Nawaar, with the \
                    domain experts it holds: ask "who gives what to whom, when does money move, who carries the \
                    risk", and bring the expert's answer here in their words. Helix's worldwide ideas are \
                    suggestions (edrak.recall_suggestions), never proposals: when a person describes one in their \
                    own words, name its SUG- reference as inspiredBy, with your sessionId and their words verbatim \
                    in sourceQuotes — the suggestion gains their affirmation; its own sentence read back is refused. \
                    A proposal is not truth: it is PROPOSED until a person with validate authority over every \
                    one of its domains confirms it; agents never confirm. The domains must be governed, and every \
                    EXP- and SVC- named must exist, or nothing is recorded. The first domain plus the name is the \
                    pattern's identity: the same pattern proposed again returns the one that stands, and a \
                    different wording becomes its next version once nothing is waiting. When the person corrected \
                    a wording of yours still waiting ("not 400, about 300"), send the correction with supersedes \
                    {version, sourceQuotes}, quoting them: the pending version is withdrawn and this one proposed \
                    in one step, under the rules of edrak.withdraw_proposal. \
                    ADR-107: when EdrakQi asked your session for a transaction pattern (a KRQ- request, \
                    delivered as KERNEL_REQUEST), answer it here with answersRequest=KRQ-… and the person's \
                    words in evidence; the request's area is among the domainCodes.""")
    public ProposalResult proposeTransactionPattern(
            @McpToolParam(description = "What the pattern is called, e.g. \"Pay on delivery with escrow\".",
                    required = true) String name,
            @McpToolParam(description = "What is transacted, in one sentence.", required = true) String summary,
            @McpToolParam(description = "Governed domain codes, e.g. [\"merchant\"]. The first is half of the "
                    + "identity; every one's authority must confirm.", required = true) List<String> domainCodes,
            @McpToolParam(description = "Who takes part: [{role, description}].", required = false)
            List<TransactionShape.Party> parties,
            @McpToolParam(description = "Value given by whom to whom, and when: [{from, to, what, when}].",
                    required = false) List<TransactionShape.Exchange> exchanges,
            @McpToolParam(description = "The steps in order: [{order, actor, action, kind}]; order defaults to the "
                    + "position, kind to OTHER.", required = false) List<TransactionShape.Step> steps,
            @McpToolParam(description = "Where the money goes, in words.", required = false) String moneyFlow,
            @McpToolParam(description = "How and when it settles.", required = false) String settlement,
            @McpToolParam(description = "What makes the parties trust each other.", required = false)
            List<String> trustRules,
            @McpToolParam(description = "How a dispute ends.", required = false) List<String> disputeRules,
            @McpToolParam(description = "Who carries which risk: [{risk, carriedBy}].", required = false)
            List<TransactionShape.RiskCarrier> riskCarriers,
            @McpToolParam(description = "Where else in the world this pattern is seen.", required = false)
            List<String> seenIn,
            @McpToolParam(description = "Experiences it happens in, e.g. [\"EXP-00000001\"]; each must exist.",
                    required = false) List<String> experienceRefs,
            @McpToolParam(description = "Services it runs through, e.g. [\"SVC-00000003\"]; each must exist.",
                    required = false) List<String> serviceRefs,
            @McpToolParam(description = "The speaker's own words this rests on, verbatim — never your summary. "
                    + "Each is matched against the sealed transcript; one no statement contains stays unresolved, "
                    + "which the person deciding will see.", required = false) List<String> sourceQuotes,
            @McpToolParam(description = "The turns the words came from, e.g. [\"SES-00000012#t3\"].",
                    required = false) List<String> turns,
            @McpToolParam(description = "PUBLIC, INTERNAL, CONFIDENTIAL or RESTRICTED. Defaults to INTERNAL.",
                    required = false) Classification classification,
            @McpToolParam(description = "The session id edrak.relationship_open gave you, when inside a "
                    + "conversation; recorded as where it was proposed.", required = false) String sessionId,
            @McpToolParam(description = "The Helix suggestion (SUG- reference) the person's description answers, "
                    + "when you asked about it openly. Needs sessionId and the person's words in sourceQuotes.",
                    required = false) String inspiredBy,
            @McpToolParam(description = "The person corrected your pending wording: {version, sourceQuotes} — the "
                    + "version they corrected, and their words doing so, verbatim, from turns of this session "
                    + "synced after it. Withdraws it and proposes this one, both or neither. Needs sessionId; "
                    + "the name and first domain must be the same pattern's.", required = false)
            com.isc.edrak.withdrawal.Supersedes supersedes,
            @McpToolParam(description = "ADR-107: the KRQ- request this answers, delivered to your session as "
                    + "KERNEL_REQUEST. Send evidence with it.", required = false)
            String answersRequest,
            @McpToolParam(description = "ADR-107, with a KRQ- answersRequest: the person's words as you hold "
                    + "them, each {quote, turnRef (your own id of the turn), saidAt (ISO-8601, optional), turnSha256 "
                    + "(sha256 hex of the whole turn as you hold it)}. At least one.", required = false)
            List<com.isc.edrak.pain.revelation.PainRevelations.Quote> evidence) {
        if (supersedes != null && inspiredBy != null && !inspiredBy.isBlank()) {
            throw com.isc.edrak.withdrawal.Supersedes.notPending(name, supersedes.version(),
                    "a correction is the person's words, not a suggestion's: send supersedes or inspiredBy, not both");
        }
        var command = new ProposeTransactionPatternCommand(name, summary, domainCodes, parties, exchanges, steps,
                moneyFlow, settlement, trustRules, disputeRules, riskCarriers, seenIn, experienceRefs, serviceRefs,
                classification, null, sessionId, null, new TransactionEvidence(sourceQuotes, turns));
        var caller = callerResolver.current();
        if (com.isc.edrak.composition.KernelRequests.names(answersRequest)) {
            if (supersedes != null || inspiredBy != null && !inspiredBy.isBlank()) {
                throw new IllegalArgumentException("An answer to a kernel request is a new proposal: send "
                        + "answersRequest without supersedes or inspiredBy.");
            }
            var answered = kernelRequests.getObject().answer(answersRequest,
                    java.util.Set.of(com.isc.edrak.composition.KernelRequests.TRANSACTION_PATTERN), domainCodes,
                    evidence, caller, () -> patterns.propose(command, null, caller),
                    r -> new com.isc.edrak.composition.KernelRequests.Made(r.ref(), r.version()));
            return new ProposalResult(answered.ref(), answered.version(), answered.state(), answered.created(),
                    answered.newVersion(), answered.origin(), answered.confidence(),
                    TransactionViews.PROPOSAL_STANDING);
        }
        if (answersRequest != null && !answersRequest.isBlank() || evidence != null && !evidence.isEmpty()) {
            throw new IllegalArgumentException("answersRequest names a KRQ- request EdrakQi delivered to you, and "
                    + "evidence goes with it.");
        }
        var p = inspiredBy != null && !inspiredBy.isBlank()
                ? OriginSession.in(sessionId, () -> inspired.getObject().propose(command, sourceQuotes, sessionId,
                        inspiredBy, caller))
                : OriginSession.in(sessionId, () -> patterns.propose(command, supersedes, caller));
        return new ProposalResult(p.ref(), p.version(), p.state(), p.created(), p.newVersion(), p.origin(),
                p.confidence(), TransactionViews.PROPOSAL_STANDING);
    }

    @McpTool(name = TOOL_GET_TRANSACTION_PATTERN,
            description = """
                    Read one transaction pattern by its TXP- id: the wording that stands (CONFIRMED, else the \
                    latest PROPOSED), with every version you may read. A PROPOSED or EXTERNAL_AGENT (confidence \
                    0.5) wording is somebody's proposal, not ISC's knowledge; say so when you use it. A pattern \
                    above your clearance reads as not found.""")
    public PatternDetail getTransactionPattern(
            @McpToolParam(description = "Transaction pattern id, e.g. TXP-00000001.", required = true) String ref) {
        var caller = callerResolver.current();
        var current = TransactionViews.Pattern.from(patterns.require(ref, caller));
        var versions = patterns.versions(ref, caller).stream().map(TransactionViews.Pattern::from).toList();
        return new PatternDetail(current, versions);
    }

    @McpTool(name = TOOL_RECALL_TRANSACTION_PATTERNS,
            description = """
                    List the transaction patterns on the record, narrowed by domain, experience, service and \
                    words: one per pattern, its CONFIRMED wording else its PROPOSED one, confirmed first, with \
                    ids and states. For Nawaar before proposing one (so the experts refine what exists instead of \
                    naming it twice), and for anyone composing an experience. PROPOSED is not truth.""")
    public PatternRecall recallTransactionPatterns(
            @McpToolParam(description = "A governed domain code.", required = false) String domainCode,
            @McpToolParam(description = "Only patterns naming this experience, e.g. EXP-00000001.", required = false)
            String experienceRef,
            @McpToolParam(description = "Only patterns naming this service, e.g. SVC-00000003.", required = false)
            String serviceRef,
            @McpToolParam(description = "Words to find in the name, summary or where it is seen.", required = false)
            String text,
            @McpToolParam(description = "At most this many (default 50, at most 200).", required = false)
            Integer limit) {
        var found = patterns.recall(new TransactionPatternRegister.Filter(domainCode, experienceRef, serviceRef, text,
                limit), callerResolver.current()).stream().map(TransactionViews.PatternSummary::from).toList();
        return new PatternRecall(found, found.size(), "CONFIRMED is what a person with authority stands behind; "
                + "PROPOSED waits for one, and confidence 0.5 marks an outside agent's suggestion.");
    }

    @McpTool(name = TOOL_PROPOSE_SERVICE,
            description = """
                    Propose a service: something a domain offers that experiences use (merchant → terminal \
                    rental). For Nawaar, with the domain experts it holds, as it breaks a domain into \
                    experiences, services and transaction patterns (ADR-069); Helix's suggestions arrive the \
                    same way through EdrakQi's enrichment path. A proposal is not truth: it is PROPOSED until a \
                    person with validate authority over its domain confirms it; agents never confirm. The domain \
                    must be governed, and the COMP- and every EXP- named must exist, or nothing is recorded. The \
                    domain plus the name is its identity: one pending wording per service. When the person \
                    corrected a wording of yours still waiting, send the correction (same name and domain) with \
                    supersedes {version, sourceQuotes}, quoting them: the pending version is withdrawn and this \
                    one proposed in one step, under the rules of edrak.withdraw_proposal.""")
    public ProposalResult proposeService(
            @McpToolParam(description = "What the service is called.", required = true) String name,
            @McpToolParam(description = "What it offers, in words.", required = false) String description,
            @McpToolParam(description = "A governed domain code.", required = true) String domainCode,
            @McpToolParam(description = "The component it belongs to, e.g. COMP-00000002; must exist.",
                    required = false) String componentRef,
            @McpToolParam(description = "Experiences it serves, e.g. [\"EXP-00000001\"]; each must exist.",
                    required = false) List<String> experienceRefs,
            @McpToolParam(description = "Capability registry ids it rests on, as ISC's register holds them "
                    + "(edrak.get_definitions with kind CAPABILITY), e.g. [\"cap.verify-identity\"]; for what ISC "
                    + "does not hold yet, a declared gap gap.<short-name>. Anything else is answered in "
                    + "capabilityWarnings, and confirming is refused (CAPABILITY_REF_UNRESOLVED).",
                    required = false) List<String> capabilityRefs,
            @McpToolParam(description = "The speaker's own words this rests on, verbatim.", required = false)
            List<String> sourceQuotes,
            @McpToolParam(description = "The turns the words came from, e.g. [\"SES-00000012#t3\"].",
                    required = false) List<String> turns,
            @McpToolParam(description = "PUBLIC, INTERNAL, CONFIDENTIAL or RESTRICTED. Defaults to INTERNAL.",
                    required = false) Classification classification,
            @McpToolParam(description = "The session id edrak.relationship_open gave you, when inside a "
                    + "conversation; recorded as where it was proposed.", required = false) String sessionId,
            @McpToolParam(description = "The person corrected your pending wording: {version, sourceQuotes} — the "
                    + "version they corrected, and their words doing so, verbatim, from turns of this session "
                    + "synced after it. Withdraws it and proposes this one, both or neither. Needs sessionId.",
                    required = false) com.isc.edrak.withdrawal.Supersedes supersedes) {
        var command = new ProposeServiceCommand(name, description, domainCode, componentRef, experienceRefs,
                capabilityRefs, classification, null, sessionId, null, new TransactionEvidence(sourceQuotes, turns));
        var p = OriginSession.in(sessionId, () -> services.propose(command, supersedes, callerResolver.current()));
        return new ProposalResult(p.ref(), p.version(), p.state(), p.created(), p.newVersion(), p.origin(),
                p.confidence(), TransactionViews.PROPOSAL_STANDING, p.capabilityWarnings());
    }

    @McpTool(name = TOOL_GET_SERVICE,
            description = """
                    Read one service by its SVC- id: the wording that stands (CONFIRMED, else the latest \
                    PROPOSED), with every version you may read. PROPOSED is somebody's proposal, not ISC's \
                    knowledge. A service above your clearance reads as not found.""")
    public ServiceDetail getService(
            @McpToolParam(description = "Service id, e.g. SVC-00000001.", required = true) String ref) {
        var caller = callerResolver.current();
        var current = TransactionViews.Service.from(services.require(ref, caller));
        var versions = services.versions(ref, caller).stream().map(TransactionViews.Service::from).toList();
        return new ServiceDetail(current, versions);
    }
}
