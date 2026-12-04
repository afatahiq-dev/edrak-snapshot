package com.isc.edrak.review;

import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * ADR-089 over MCP: the builder reports its build after acknowledging the request (BUILDING, then BUILT with the
 * evidence of delivery), and the agent that heard the people proposes whether the live build relieved the pain. Thin
 * adapters: every rule is {@link BuildDeliveryService}'s and {@link BuildOutcomeService}'s. LIVE, and the decision on
 * an outcome, are a person's over REST. Agent-facing only; the console chat does not hold them.
 */
@Component
public class BuildMcpTools {

    public static final String TOOL_REPORT_BUILD = "edrak.report_build";
    public static final String TOOL_PROPOSE_BUILD_OUTCOME = "edrak.propose_build_outcome";
    public static final String TOOL_BUILD_REQUESTS = "edrak.build_requests";
    public static final String TOOL_BUILD_REQUEST = "edrak.build_request";
    public static final String TOOL_BUILD_ACKNOWLEDGE = "edrak.build_acknowledge";

    /**
     * One build request in the builder's queue: what to build, as which version, handed over when and by whom, and
     * what it rests on (audit item 8: CAPABILITIES, PROMISES or MIXED; null on a request issued before V153).
     */
    public record QueuedBuild(String buildRef, String state, String experience, String assembly, String issuedBy,
                              String issuedAt, String restsOn) {
        static QueuedBuild of(BuildRequestStore.Row row) {
            return new QueuedBuild(row.publicId(), row.state(), row.experiencePublicId() + "@" + row.experienceVersion(),
                    row.assemblyPublicId() == null ? null : row.assemblyPublicId() + "@" + row.assemblyVersion(),
                    row.issuedBy(), row.issuedAt(), row.restsOn());
        }
    }

    /** Where the build stands after the report, and what follows. */
    public record BuildAnswer(String buildRef, String state, String experience, Map<String, Object> delivery,
                              String next) {
    }

    /** The outcome as proposed. */
    public record OutcomeAnswer(String ref, String buildRef, String pain, String relief, String state, String next) {
    }

    /** One of the people's words, as the tool takes it. */
    public record Quote(
            @McpToolParam(description = "The session it was said in: one of your own, SES-…") String session,
            @McpToolParam(description = "The turn's reference in that session, when you have it.", required = false)
            String turnRef,
            @McpToolParam(description = "Their words, verbatim, at least three words.") String text) {
    }

    /** What was built for one step, as the tool takes it. */
    public record Step(
            @McpToolParam(description = "The step id, as the build request's blueprint names it.") String step,
            @McpToolParam(description = "What was built for it, in a sentence.") String built) {
    }

    private final BuildDeliveryService delivery;
    private final BuildOutcomeService outcomes;
    private final CallerIdentityResolver callerResolver;

    public BuildMcpTools(BuildDeliveryService delivery, BuildOutcomeService outcomes, CallerIdentityResolver callerResolver) {
        this.delivery = delivery;
        this.outcomes = outcomes;
        this.callerResolver = callerResolver;
    }

    @McpTool(name = TOOL_REPORT_BUILD,
            description = """
                    Report your build of a build request addressed to you (BLD-…, from a BUILD_REQUEST intervention \
                    you acknowledged). state BUILDING says you are building it (from ACKNOWLEDGED). state BUILT \
                    (DELIVERED is taken as BUILT) says it is delivered, and needs the evidence: where it runs (a URL \
                    or the app or mini-app id), the version, and for every step id in the request's blueprint what \
                    was built for it — a capability gap closed is part of it (else STEPS_NOT_REPORTED or \
                    STEP_NOT_IN_THE_BLUEPRINT). A later BUILT replaces the evidence with the new delivery. Only the \
                    builder it was addressed to reports, with its propose scope (else REPORTED_BY_THE_BUILDER), and \
                    only forward. A delivered build marks the opportunity resting on it BUILT. Then a person at ISC \
                    accepts it into service (LIVE); you never do. Record each run with edrak.record_episode naming \
                    buildRef.""")
    public BuildAnswer reportBuild(
            @McpToolParam(description = "The build request, BLD-…", required = true) String buildRef,
            @McpToolParam(description = "BUILDING, or BUILT (DELIVERED is accepted as BUILT).", required = true) String state,
            @McpToolParam(description = "BUILT: where it runs — a URL, or the app or mini-app id.", required = false)
            String where,
            @McpToolParam(description = "BUILT: the version delivered, e.g. 1.0.3.", required = false) String version,
            @McpToolParam(description = "BUILT: what was built for each step of the blueprint: [{step, built}], step "
                    + "being the step id the build request carried.", required = false)
            List<Step> steps,
            @McpToolParam(description = "Anything a person accepting it should know.", required = false) String note) {
        var built = steps == null ? null : steps.stream().map(x -> x == null ? null
                : new BuildDeliveryService.StepBuilt(x.step(), x.built())).toList();
        var row = delivery.report(buildRef, state, new BuildDeliveryService.Delivery(where, version, built, note),
                callerResolver.current());
        return new BuildAnswer(row.publicId(), row.state(), row.experiencePublicId() + "@" + row.experienceVersion(),
                row.delivery(), BuildRequestStore.BUILT.equals(row.state())
                ? "Delivered. A person at ISC with authority over the area accepts it into service (LIVE). Record its "
                + "runs with edrak.record_episode and buildRef; once it is LIVE, propose whether it relieved the pain "
                + "with edrak.propose_build_outcome, quoting the people."
                : "Building. Report BUILT with where it runs, the version and what was built per step when delivered.");
    }

    @McpTool(name = TOOL_BUILD_REQUESTS,
            description = """
                    Your build queue, as the builder (ADR-094): every build request a person at ISC handed to you \
                    that you have not yet acknowledged, oldest first — what to build (the experience and its \
                    version) and the blueprint it was handed over as (the assembly). Read one whole with \
                    edrak.build_request, then take it in hand with edrak.build_acknowledge. Under protocol 1.2 this \
                    is where you hear of a build: it is never raised in your conversations with customers.""")
    public List<QueuedBuild> buildRequests() {
        return delivery.openForTheBuilder(callerResolver.current()).stream().map(QueuedBuild::of).toList();
    }

    @McpTool(name = TOOL_BUILD_REQUEST,
            description = """
                    One build request whole: the blueprint handed to you (the experience version, every step with \
                    its capability or the gap that stands for it, who closes each gap) and where it stands, with \
                    the Experience Blueprint it was handed over as under blueprint: {ref BLP-…, version, sha256}, \
                    null on a request issued before blueprints were. restsOn says what the steps rest on: \
                    CAPABILITIES (only what stands), PROMISES (every step on a gap accepted and not yet resolved) or \
                    MIXED, and promisedGaps lists those GAP- ids (both null before 3 November 2026). A promised gap \
                    ISC builds or acquires is not yours to build; use what ISC provides once it is resolved. Read only \
                    within your clearance.""")
    // ADR-068 amendment 1: gate carries mode, outcome, verdictRef, passed, code, failedChecks, mandatory and whether
    // a person overrode it (overridden) — never the person's written reason (BuildDeliveryService#require).
    public BuildRequestStore.Row buildRequest(
            @McpToolParam(description = "The build request, BLD-…", required = true) String buildRef) {
        return delivery.require(buildRef, callerResolver.current());
    }

    @McpTool(name = TOOL_BUILD_ACKNOWLEDGE,
            description = """
                    Take a build request in hand, as the builder it was addressed to: ISSUED or DELIVERED becomes \
                    ACKNOWLEDGED, and the request leaves your queue. Then report BUILDING and BUILT with \
                    edrak.report_build. Acknowledging twice is harmless; a withdrawn request is refused.""")
    public BuildAnswer buildAcknowledge(
            @McpToolParam(description = "The build request, BLD-…", required = true) String buildRef) {
        var row = delivery.acknowledge(buildRef, callerResolver.current());
        return new BuildAnswer(row.publicId(), row.state(), row.experiencePublicId() + "@" + row.experienceVersion(),
                row.delivery(), "Acknowledged. Report BUILDING when you start, and BUILT with where it runs, the version "
                + "and what was built per step, with edrak.report_build.");
    }

    @McpTool(name = TOOL_PROPOSE_BUILD_OUTCOME,
            description = """
                    Propose whether a LIVE build relieved a pain the experience was built to remove, as the people \
                    who use it said: RELIEVED, PARTLY or NOT_RELIEVED. Name the confirmed PAIN- the experience is \
                    related to or was composed from (else PAIN_NOT_OF_THIS_EXPERIENCE), quote the people verbatim \
                    from a person's turn of one of your own sessions (sync the turn first), and say who said it by \
                    their part — never a name or a number. It stays PROPOSED until a person with authority over the \
                    area confirms or rejects it; a confirmed outcome is kept on the pain and told to Helix without \
                    the people's words. One waiting outcome per build and pain.""")
    public OutcomeAnswer proposeBuildOutcome(
            @McpToolParam(description = "The live build, BLD-…", required = true) String buildRef,
            @McpToolParam(description = "The pain, PAIN-…", required = true) String pain,
            @McpToolParam(description = "RELIEVED, PARTLY or NOT_RELIEVED.", required = true) String relief,
            @McpToolParam(description = "The people's words, verbatim (at least three words each): [{session, "
                    + "turnRef?, text}], from turns of your own sessions.", required = true)
            List<Quote> quotes,
            @McpToolParam(description = "Who said it, by their part, e.g. \"the merchant\".", required = true)
            String saidBy) {
        var o = outcomes.propose(buildRef, pain, relief, quotes == null ? null : quotes.stream().map(q -> q == null ? null
                : new BuildOutcomeService.Quote(q.session(), q.turnRef(), q.text())).toList(), saidBy, callerResolver.current());
        return new OutcomeAnswer(o.ref(), o.build(), o.pain(), o.relief(), o.state(),
                "PROPOSED: a person with authority over the area confirms or rejects it.");
    }
}
