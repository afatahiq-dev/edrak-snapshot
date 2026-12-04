package com.isc.edrak.pain;

import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * The expert's answer to a challenge, over MCP (ADR-100 part B): {@code edrak.revise_pain},
 * {@code edrak.reaffirm_pain} and (ADR-103 part A) {@code edrak.record_answer}, for the agent in the conversation with the expert (Nawaar) or the person (Labeeb). A thin
 * adapter: every rule is {@link PainRevisions}', every write the register's. Neither confirms anything or decides a
 * contest.
 */
@Component
public class PainRevisionMcpTools {

    public static final String TOOL_REVISE_PAIN = "edrak.revise_pain";
    public static final String TOOL_REAFFIRM_PAIN = "edrak.reaffirm_pain";
    public static final String TOOL_RECORD_ANSWER = "edrak.record_answer";

    private final PainRevisions revisions;
    private final MoveAnswers answers;
    private final CallerIdentityResolver callerResolver;

    public PainRevisionMcpTools(PainRevisions revisions, MoveAnswers answers, CallerIdentityResolver callerResolver) {
        this.revisions = revisions;
        this.answers = answers;
        this.callerResolver = callerResolver;
    }

    @McpTool(name = TOOL_REVISE_PAIN,
            description = """
                    The person answered a move EdrakQi directed (a challenge, a question about a pain) and their \
                    answer changes the pain's hypothesis: propose the pain's next wording, with why. kind REVISION: \
                    the hypothesis changed; REFINEMENT: narrowed or sharpened, the same claim. When they hold it \
                    unchanged, use edrak.reaffirm_pain instead.
                    \
                    The new wording is PROPOSED, also when the version revised is CONFIRMED: that one stays in force \
                    until a person with authority over the area confirms the new one, which then supersedes it. \
                    Revising the pending wording withdraws it on the person's words (your own proposal only). One \
                    pending wording per pain: a CONFIRMED pain with one waiting is refused, naming it. The statement \
                    and every sourceQuote must be found word for word (at least three words) in a person's turn of \
                    your own session, synced after the move you answer — exactly as edrak.propose_pain holds them. \
                    answering names that move: the DIR- directive, or <agendaVersion>/<KIND>[/<ref>] from the agenda \
                    the sync answered with (e.g. 412/RESOLVE_CONTRADICTION/PAIN-00000031). causedBy names what \
                    prompted it: SUG-, CHA-, KN-, PCT- references. The session, the turn, the move and the causes \
                    are recorded on the version and shown in the pain's history. A proposal is not truth: never say \
                    it is confirmed.""")
    public PainRevisions.Revision revisePain(
            @McpToolParam(description = "Your session with the person (edrak.relationship_open's sessionId).",
                    required = true) String sessionId,
            @McpToolParam(description = "The pain revised: its PAIN- reference.", required = true) String pain,
            @McpToolParam(description = "The version the answer revises: the CONFIRMED one, or the pending one.",
                    required = true) Long revises,
            @McpToolParam(description = "REVISION (the hypothesis changed) or REFINEMENT (narrowed or sharpened, the "
                    + "same claim).", required = true) String kind,
            @McpToolParam(description = "The new statement, in the person's words, verbatim from a turn of the session.",
                    required = true) String statement,
            @McpToolParam(description = "BCP-47 tag of the statement: ar, en, ar-IQ.", required = true) String language,
            @McpToolParam(description = "The person's words giving the answer, each verbatim from a turn synced after "
                    + "the move answered. At least one.", required = true) List<String> sourceQuotes,
            @McpToolParam(description = "The move you were answering: DIR-… or <agendaVersion>/<KIND>[/<ref>].",
                    required = true) String answering,
            @McpToolParam(description = "What prompted the answer: SUG-, CHA-, KN-, PCT- references (at most 8).",
                    required = false) List<String> causedBy) {

        return com.isc.edrak.session.OriginSession.in(sessionId, () -> revisions.revise(new PainRevisions.Revise(
                sessionId, pain, revises, kind, statement, language, sourceQuotes, answering, causedBy),
                callerResolver.current()));
    }

    @McpTool(name = TOOL_REAFFIRM_PAIN,
            description = """
                    The person, faced with a challenge EdrakQi directed you to put, holds the pain's hypothesis: \
                    record their reaffirmation (PRA-) in their own words, with the evidence they cite and why. The \
                    pain is unchanged; the reaffirmation is evidence, shown in the pain's history. The sourceQuotes \
                    must be found word for word (at least three words) in a person's turn of your own session, synced \
                    after the move answered (answering: DIR-… or <agendaVersion>/<KIND>[/<ref>]). causedBy names the \
                    challenge: SUG-, CHA-, KN-, PCT-. When a PCT- names a standing contest of this pain, the \
                    reaffirmation is attached to it as evidence for the expert's response only if your session is \
                    attributed EXPERT (a person said whose testimony it is); otherwise it is recorded and the answer \
                    says why it was not attached. You never answer or decide a contest: the expert answers it and a \
                    second person decides it.""")
    public PainRevisions.Reaffirmation reaffirmPain(
            @McpToolParam(description = "Your session with the person (edrak.relationship_open's sessionId).",
                    required = true) String sessionId,
            @McpToolParam(description = "The pain held: its PAIN- reference.", required = true) String pain,
            @McpToolParam(description = "The version held; omit for the one in force (or the pending one when none "
                    + "is confirmed).", required = false) Long version,
            @McpToolParam(description = "The person's words holding it, each verbatim from a turn synced after the "
                    + "move answered. At least one.", required = true) List<String> sourceQuotes,
            @McpToolParam(description = "References the person's answer rests on (KN-, EXP-, SRC-, …). Optional.",
                    required = false) List<String> evidence,
            @McpToolParam(description = "The move you were answering: DIR-… or <agendaVersion>/<KIND>[/<ref>].",
                    required = true) String answering,
            @McpToolParam(description = "The challenge answered: SUG-, CHA-, KN-, PCT- references (at most 8).",
                    required = false) List<String> causedBy,
            @McpToolParam(description = "Your idempotency key for this call (any text, at most 128 characters). A retry "
                    + "with the same key and content returns the reaffirmation already recorded; the same key with "
                    + "other content is refused (REQUEST_ID_REUSED).", required = false) String requestId) {

        return com.isc.edrak.session.OriginSession.in(sessionId, () -> revisions.reaffirm(new PainRevisions.Reaffirm(
                sessionId, pain, version, sourceQuotes, evidence, answering, causedBy, clipKey(requestId)),
                callerResolver.current()));
    }

    @McpTool(name = TOOL_RECORD_ANSWER,
            description = """
                    Record the person's answer to a move EdrakQi directed (most often INVESTIGATE), linked to that                     move, as exactly one kind: REVISES (the hypothesis changed: send statement and language, it is                     proposed as the pain's next wording through edrak.revise_pain's rules), REFINES (narrowed or                     sharpened, the same claim: statement and language too), REAFFIRMS (they hold it: recorded as a                     PRA- through edrak.reaffirm_pain's rules, with their evidence), NEW_UNCERTAINTY (it depends, they                     are unsure, something else may be going on), NEW_FACET (they raised something the move did not ask                     about), NEEDS_MORE_INVESTIGATION (they cannot answer yet: they need to check, ask someone, look                     at records). For NEW_UNCERTAINTY and NEW_FACET send note: a few words of yours naming what was                     raised; it is recorded PROPOSED, awaiting a person, and is never a finding.                     NEEDS_MORE_INVESTIGATION closes nothing: the question may be asked again later.
                                        answering names the move: <agendaVersion>/<KIND>[/<ref>] from the agenda (e.g.                     412/INVESTIGATE/SUG-00000031) or the DIR- directive. pain must be the pain the move named.                     questionKey: the move's args.questionKey when it carries one. Every sourceQuote must be found word                     for word (at least three words) in a person's turn of your session synced after the move. Send a                     requestId so a retry does not record the answer twice. Nothing here confirms anything.""")
    public MoveAnswers.Answer recordAnswer(
            @McpToolParam(description = "Your session with the person (edrak.relationship_open's sessionId).",
                    required = true) String sessionId,
            @McpToolParam(description = "The pain the move named: its PAIN- reference.", required = true) String pain,
            @McpToolParam(description = "The version the answer is about; omit for the one in force (for REVISES / "
                    + "REFINES, the pending wording when there is one).", required = false) Long version,
            @McpToolParam(description = "REVISES, REFINES, REAFFIRMS, NEW_UNCERTAINTY, NEW_FACET or "
                    + "NEEDS_MORE_INVESTIGATION.", required = true) String kind,
            @McpToolParam(description = "The move answered: <agendaVersion>/<KIND>[/<ref>] or DIR-….",
                    required = true) String answering,
            @McpToolParam(description = "The move's args.questionKey, when it carries one.", required = false)
            String questionKey,
            @McpToolParam(description = "The person's words giving the answer, each verbatim from a turn synced after "
                    + "the move. At least one.", required = true) List<String> sourceQuotes,
            @McpToolParam(description = "REVISES / REFINES: the new statement, in the person's words.",
                    required = false) String statement,
            @McpToolParam(description = "REVISES / REFINES: BCP-47 tag of the statement (ar, en).", required = false)
            String language,
            @McpToolParam(description = "REAFFIRMS: references the person's answer rests on (KN-, EXP-, SRC-, …).",
                    required = false) List<String> evidence,
            @McpToolParam(description = "NEW_UNCERTAINTY / NEW_FACET: what was raised, in a few words of yours "
                    + "(at most 600 characters).", required = false) String note,
            @McpToolParam(description = "What prompted the answer: SUG-, CHA-, KN-, PCT- references (at most 8). The "
                    + "move's SUG- is added when absent.", required = false) List<String> causedBy,
            @McpToolParam(description = "Your idempotency key for this call (at most 128 characters).",
                    required = false) String requestId) {

        return com.isc.edrak.session.OriginSession.in(sessionId, () -> answers.record(new MoveAnswers.Record(
                sessionId, pain, version, kind, answering, questionKey, sourceQuotes, statement, language, evidence,
                note, causedBy, clipKey(requestId)), callerResolver.current()));
    }

    private static String clipKey(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return null;
        }
        var key = requestId.strip();
        if (key.length() > 128) {
            throw new IllegalArgumentException("requestId is at most 128 characters.");
        }
        return key;
    }
}
