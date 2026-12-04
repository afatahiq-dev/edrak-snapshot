package com.isc.edrak.withdrawal;

import java.time.Instant;
import java.util.List;

/**
 * What a reader sees of a withdrawn version (ADR-081, decision 4): who took it
 * back, in which conversation, why, and the person's words. Every REST and MCP
 * view of a service, transaction pattern, solution, pain, experience and
 * knowledge version carries it as {@code withdrawal}, null unless the version
 * is WITHDRAWN.
 *
 * @param agentId             the agent that withdrew it, which is the agent that proposed it
 * @param sessionId           the session it was proposed in and withdrawn from
 * @param quotes              the person's words, verbatim, with the turns they were spoken in
 * @param at                  when it was withdrawn
 * @param supersededByVersion the version that replaced it, when it was a correction; null for a withdrawal
 */
public record Withdrawal(String agentId, String sessionId, String reason, List<Quote> quotes, Instant at,
                         Long supersededByVersion) {

    /** One of the person's turns: {@code {"turnRef": "SES-…#t7", "text": "not 400, about 300"}}. */
    public record Quote(String turnRef, String text) {
    }

    /**
     * The withdrawal of a WITHDRAWN version, read from {@code proposal_withdrawal}
     * when a version entity is first asked for it ({@link WithdrawalReader}).
     * Read on demand rather than mapped: a version is loaded by native queries
     * too, which a mapped column would break, and only a withdrawn version is
     * ever asked. Null when none is recorded, or where nothing reads the table.
     */
    public static Withdrawal of(ProposalKind kind, String ref, long version) {
        var reader = WithdrawalReader.current();
        return reader == null ? null : reader.find(kind, ref, version);
    }
}
