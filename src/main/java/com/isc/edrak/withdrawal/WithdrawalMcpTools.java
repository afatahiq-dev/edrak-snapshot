package com.isc.edrak.withdrawal;

import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * ADR-081 over MCP: an agent withdraws what the person took back. A thin
 * adapter, as the other tool classes are: the caller is resolved from the
 * bearer token and every rule is {@link Withdrawals}' and the register's.
 * Agent-facing only; the console chat does not hold it (a person decides a
 * proposal instead).
 */
@Component
public class WithdrawalMcpTools {

    public static final String TOOL_WITHDRAW_PROPOSAL = "edrak.withdraw_proposal";

    /**
     * What a withdrawal left.
     *
     * @param retired whether the object was retired with it, nothing else of it standing
     */
    public record WithdrawResult(String ref, long version, String state, boolean retired, Withdrawal withdrawal,
                                 String standing) {
    }

    private final ProposalWithdrawals withdrawals;
    private final CallerIdentityResolver callerResolver;

    public WithdrawalMcpTools(ProposalWithdrawals withdrawals, CallerIdentityResolver callerResolver) {
        this.withdrawals = withdrawals;
        this.callerResolver = callerResolver;
    }

    @McpTool(name = TOOL_WITHDRAW_PROPOSAL,
            description = """
                    Withdraw a proposal of yours that the person took back. Use it when the person corrected, \
                    withdrew or disowned something you proposed ("not 400, about 300", "forget that", "that's not \
                    mine"): quote them. To replace the wording with their correction in one step, propose again \
                    with supersedes {version, sourceQuotes} instead (propose_service, propose_transaction_pattern, \
                    propose_solution, propose_pain, propose_experience); knowledge (KN-) is only withdrawn, then \
                    proposed again. Takes a SVC-, TXP-, SOL-, PAIN-, EXP- or KN- reference and the version, \
                    still PROPOSED. Only the agent whose credential proposed that version may withdraw it, and only \
                    from the session it was proposed in (else NOT_YOUR_PROPOSAL); a version a person confirmed, \
                    rejected or deferred is theirs (ALREADY_DECIDED). sourceQuotes are the person's own words, \
                    verbatim, from turns of that session synced after the proposal: sync the turn first, never \
                    paraphrase (else NO_PERSONS_WORD). You never withdraw on your own judgement. The version \
                    becomes WITHDRAWN, kept on the record with the person's words and your reason, and leaves the \
                    review queue; an object with nothing else standing is retired. At most 3 withdrawals or \
                    supersessions of one object per session: the fourth is refused ASK_A_PERSON and the point goes \
                    to a person with the session's quotes — tell the person a reviewer will settle it.""")
    public WithdrawResult withdrawProposal(
            @McpToolParam(description = "The session id edrak.relationship_open gave you: the session the version "
                    + "was proposed in, where the person took it back.", required = true) String sessionId,
            @McpToolParam(description = "The proposal, e.g. SVC-00000072, TXP-00000003, SOL-00000001, "
                    + "PAIN-00000012, EXP-00000004 or KN-00000020.", required = true) String ref,
            @McpToolParam(description = "The pending version the person took back.", required = true) Long version,
            @McpToolParam(description = "Why, in a sentence: what the person corrected, withdrew or disowned.",
                    required = true) String reason,
            @McpToolParam(description = "The person's words taking it back, verbatim (at least three words each), "
                    + "from turns of this session synced after the proposal.", required = true)
            List<String> sourceQuotes) {
        var w = withdrawals.withdraw(sessionId, ref, version, reason, sourceQuotes, callerResolver.current());
        return new WithdrawResult(w.ref(), w.version(), w.state(), w.retired(), w.withdrawal(),
                "WITHDRAWN is the person's word on the record, not a decision: the version is kept, struck "
                        + "through, with their words. If they now say something else, propose what they say now.");
    }
}
