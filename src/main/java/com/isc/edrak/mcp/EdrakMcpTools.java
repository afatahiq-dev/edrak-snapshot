package com.isc.edrak.mcp;

import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * The Edrak MCP tool surface (specification section 16).
 *
 * <p>A thin adapter. Every method resolves the caller from the bearer token the
 * transport authenticated and hands off to {@link McpToolService}; no
 * governance decision is taken here, so the MCP surface and the REST API cannot
 * enforce different rules.
 *
 * <p>Section 16 says "the initial production tool set should remain small,
 * typed and stable", and lists fifteen tools. All fifteen are declared as of
 * CC-4; earlier milestones declared only those with something behind them,
 * because a tool that answers every call with an empty result is worse than an
 * absent one — an agent cannot tell "nothing is known" from "this is not built
 * yet".
 *
 * <p>One tool is declared that section 16 does not list:
 * {@code edrak.critique_experience}. CC-5 promotes it into the contract rather
 * than leaving it an extension, and ADR-018 carries the argument. In short:
 * section 13 makes the Constitution binding on every experience, and a
 * standard an agent can read but not be measured against is advice. The
 * critique is the only tool here that answers "should this be confirmed?"
 * instead of "what is known?", and an agent asked to propose an experience
 * needs it before proposing, not after a reviewer refuses.
 */
@Component
public class EdrakMcpTools {

    private final McpToolService toolService;
    private final CallerIdentityResolver callerResolver;
    private final com.isc.edrak.limits.RecallRateLimiter rateLimiter;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.intervention.InterventionTriggers> triggers;
    /** propose_experience citing a Helix suggestion ({@code inspiredBy}); its rule is the suggestion package's. */
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.suggestion.agent.ExperienceInspiredBy> inspired;
    /** propose_knowledge citing a Helix suggestion ({@code inspiredBy}); the same package's rule. */
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.suggestion.agent.KnowledgeInspiredBy> inspiredKnowledge;

    /** ADR-107 B: an answer to a kernel request (KRQ-) is made through it. */
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.composition.KernelRequests> kernelRequests;

    public EdrakMcpTools(McpToolService toolService, CallerIdentityResolver callerResolver,
                         com.isc.edrak.limits.RecallRateLimiter rateLimiter,
                         org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.intervention.InterventionTriggers> triggers,
                         org.springframework.beans.factory.ObjectProvider<com.isc.edrak.suggestion.agent.ExperienceInspiredBy> inspired,
                         org.springframework.beans.factory.ObjectProvider<com.isc.edrak.suggestion.agent.KnowledgeInspiredBy> inspiredKnowledge) {
        this.inspired = inspired;
        this.inspiredKnowledge = inspiredKnowledge;
        this.toolService = toolService;
        this.callerResolver = callerResolver;
        this.rateLimiter = rateLimiter;
        this.triggers = triggers;
    }

    @McpTool(name = McpToolService.TOOL_RECALL,
            description = """
                    Recall governed enterprise knowledge for a natural-language question. \
                    Returns canonical objects with their identity, version, lifecycle state, \
                    authority level, effective dates and the source evidence behind them, plus \
                    any conflicts between confirmed claims and warnings that should temper \
                    confidence. Only knowledge the calling identity is cleared to read is \
                    returned. Prefer this over reasoning from memory: it answers from what the \
                    enterprise has confirmed, not from what a model recalls. answerability is \
                    the verdict on knowledge: ANSWERED means at least one knowledge object bears \
                    on the question. Related experiences may come back beside \
                    INSUFFICIENT_KNOWLEDGE; they are what was tried, not what is known.""")
    public McpToolService.RecallToolResult recall(
            @McpToolParam(description = "The question, in natural language.", required = true)
            String question,
            @McpToolParam(description = "Domain codes to search. Narrows the "
                    + "search and the authority filter.", required = false)
            List<String> domains,
            @McpToolParam(description = "Maximum objects to return. Defaults to 10.",
                    required = false)
            Integer limit,
            @McpToolParam(description = "Include superseded versions as well as current truth. "
                    + "Use only when the question is about history.", required = false)
            Boolean includeSuperseded,
            @McpToolParam(description = "Also search work that is not yet institutional truth. Off by default, because \"what does ISC know\" is a question about confirmed "
                    + "knowledge and the honest answer never includes drafts. Turn it on to pick up work another agent has proposed and nobody has confirmed yet; every "
                    + "such object comes back with institutionalAuthority false. Needs the scope to take part in proposals.", required = false)
            Boolean includeProposed,
            @McpToolParam(description = "Hub conversation id, echoed into the context envelope.",
                    required = false)
            String conversationId,
            @McpToolParam(description = "The session this recall is part of, as edrak.relationship_open gave it to you, "
                    + "e.g. SES-00000412. Send it whenever you are in a session. What comes back is the same either way; "
                    + "what changes is where EdrakQi speaks back to you. A recall can surface a contradiction, an expiring "
                    + "belief or a gap in what the enterprise knows, and that notice belongs in the conversation the recall "
                    + "was part of. Without this EdrakQi has to guess which of your conversations that was, and it guesses "
                    + "wrong most often for the agent holding several at once.", required = false)
            String sessionId) {

        var caller = callerResolver.current();
        // Threat-model gap 6: one permit per credential before recall runs. A
        // refusal is a tool error with the same text the REST 429 carries.
        rateLimiter.acquire(caller, "mcp:" + McpToolService.TOOL_RECALL);
        var result = toolService.recall(question, domains, limit,
                includeSuperseded != null && includeSuperseded,
                includeProposed != null && includeProposed,
                conversationId, caller);
        // ARP-001 activation: what governed state says about what was just returned (after the read, outside its transaction).
        //
        // Inside the origin session when the caller named one (ruling R-C,
        // 2026-10-01). Until 4 October 2026 recall was the one governed act
        // that could not say which conversation it belonged to, so both the
        // notice and the record of what the session had seen went to every live
        // session of the credential: on staging, 243 sessions claiming 7,228
        // touches without ever having held a turn. The parameter above is how an
        // agent stops that being a guess.
        com.isc.edrak.session.OriginSession.run(sessionId,
                () -> triggers.ifAvailable(t -> t.onRecall(caller, result.recall())));
        return result;
    }

    @McpTool(name = McpToolService.TOOL_GET_CONSTRAINTS,
            description = """
                    Get the confirmed rules and policies governing one or more domains, as \
                    constraints an experience or capability must respect. Returns governed \
                    knowledge with authority and provenance, filtered to what the calling \
                    identity may read. Note that this is domain-scoped governed recall: \
                    capability incompatibilities and policy relationships arrive with the \
                    cognitive graph.""")
    public McpToolService.RecallToolResult getConstraints(
            @McpToolParam(description = "Domain codes the constraints apply to.", required = true)
            List<String> domains,
            @McpToolParam(description = "What the constraints are being gathered for, which "
                    + "focuses the search.", required = false)
            String intent,
            @McpToolParam(description = "Hub conversation id.", required = false)
            String conversationId) {

        return toolService.getConstraints(domains, intent, conversationId,
                callerResolver.current());
    }

    @McpTool(name = McpToolService.TOOL_TRACE_PROVENANCE,
            description = """
                    Trace any governed object — knowledge, experience, decision, learning, \
                    pattern, assembly, principle or persona — to the evidence it rests on and \
                    the authority decisions taken on it. Answers "why does Edrak believe \
                    this?" in one shape for every object: the version and its lifecycle, who \
                    proposed it and when, the evidence — a document span with its locator, or \
                    a statement of a sealed conversation with its sequence, the speaker's \
                    function and when it was said — the objects it refers to, and the \
                    validation chain. An object nothing evidences says "no provenance \
                    evidence". Use it before relying on a claim that matters.""")
    public McpToolService.ProvenanceTrace traceProvenance(
            @McpToolParam(description = "Canonical public id, e.g. KN-00000001, EXP-00000010, "
                    + "DEC-00000003 or LRN-00000002.", required = true)
            String canonicalPublicId,
            @McpToolParam(description = "Specific version. Omit for the current confirmed one.",
                    required = false)
            Long version) {

        return toolService.traceProvenance(canonicalPublicId, version, callerResolver.current());
    }

    /** The tool as it was before ADR-107's evidence, for callers in code. */
    public McpToolService.ProposeResult proposeKnowledge(String requestId, String title, String content,
                                                         List<String> domains, List<String> concepts,
                                                         Classification classification,
                                                         List<String> sourceFragmentIds, List<String> sourceQuotes,
                                                         String sessionId, String answersRequest,
                                                         String onAuthorityOf, String inspiredBy) {
        return proposeKnowledge(requestId, title, content, domains, concepts, classification, sourceFragmentIds,
                sourceQuotes, sessionId, answersRequest, onAuthorityOf, inspiredBy, null);
    }

    @McpTool(name = McpToolService.TOOL_PROPOSE_KNOWLEDGE,
            description = """
                    Propose new knowledge for validation. The result is a PROPOSED object with \
                    no authority: it enters a queue for an authorized function to confirm or \
                    reject, and it is not recalled as enterprise truth until they do. Supply a \
                    stable requestId so that retrying a call that may have succeeded returns \
                    the original proposal instead of creating a duplicate.
                    \
                    When this answers a question EdrakQi asked you \u2014 an ACQ id from a \
                    standing notice \u2014 put that id in answersRequest. That is what joins the \
                    answer to the question; citing it in the text does nothing. If you are \
                    carrying somebody else\u0027s answer, name them in onAuthorityOf. An answer \
                    is accepted only from a conversation the question was offered to, or one \
                    that is about its experience; from anywhere else it is refused and nothing \
                    is recorded \u2014 propose the words again without answersRequest.
                    \
                    When a person made the claim, in their own words, after you asked openly \
                    about one of Helix's KNOWLEDGE suggestions (edrak.recall_suggestions), \
                    name that SUG- reference as inspiredBy, with your sessionId and the \
                    person's words verbatim in sourceQuotes: the suggestion gains their \
                    affirmation; the suggestion's own sentence read back, or copied into \
                    title or content, is refused.
                    \
                    ADR-107: when EdrakQi asked your session for knowledge or a business outcome (a KRQ- \
                    request, delivered as KERNEL_REQUEST), answer it here with answersRequest=KRQ-… and the \
                    person's words in evidence; the request's area is among the domains.""")
    public McpToolService.ProposeResult proposeKnowledge(
            @McpToolParam(description = "Stable identifier for this proposal attempt, so a "
                    + "retry is not a duplicate. A retry is the same call again: the same id from "
                    + "another conversation, or with different content, is refused \u2014 use one id "
                    + "per attempt, e.g. labeeb:<session>:<turnRef>:k1.", required = true)
            String requestId,
            @McpToolParam(description = "Short statement of the claim.", required = true)
            String title,
            @McpToolParam(description = "The claim itself.", required = true)
            String content,
            @McpToolParam(description = "Domain codes the claim belongs to — governed areas of ISC's work, "
                    + "e.g. [\"merchant\"]. Others in use today: onboarding, pension, equipment-rental, "
                    + "fmcg-distribution, food-surplus, health-consultation, kyc, aml, utility-bills. A code "
                    + "that is not a governed area is refused. Required: domain decides which function can "
                    + "validate it.", required = true)
            List<String> domains,
            @McpToolParam(description = "Concept codes describing the claim.", required = false)
            List<String> concepts,
            @McpToolParam(description = "PUBLIC, INTERNAL, CONFIDENTIAL or RESTRICTED.",
                    required = true)
            Classification classification,
            @McpToolParam(description = "Source fragment ids this claim is evidenced by: "
                    + "document spans or sealed conversation statements.", required = false)
            List<String> sourceFragmentIds,
            @McpToolParam(description = "The speaker's own words this rests on, verbatim — "
                    + "never your interpretation or paraphrase. Each quote is matched against "
                    + "the sealed transcript of the conversation and becomes a citation of the "
                    + "statement that contains it; a quote no statement contains is recorded "
                    + "as unresolved, which a validator will see.", required = false)
            List<String> sourceQuotes,
            @McpToolParam(description = "The session id edrak.relationship_open gave you, when you are "
                    + "doing this inside a conversation. It names which conversation the act belongs to, so "
                    + "the confirmation it needs is raised there and in no other. Leave it out and the "
                    + "proposal still stands and still reaches its authority on the review queue \u2014 it is "
                    + "simply announced in no conversation.", required = false)
            String sessionId,
            @McpToolParam(description = "The acquisition request this answers, e.g. ACQ-00000056, "
                    + "from a standing notice. This is what joins the answer to the question: the "
                    + "request moves to PROPOSED and closes when an authority confirms this claim. "
                    + "Citing the id inside title or content does nothing \u2014 nothing reads prose for "
                    + "it. An id that names no live request is ignored, and an id already answered "
                    + "keeps its first answer. Accepted only from a conversation the request was "
                    + "offered to or that is about its experience (pass sessionId); otherwise the "
                    + "whole call is refused.", required = false)
            String answersRequest,
            @McpToolParam(description = "The function inside the enterprise whose answer you are "
                    + "carrying, e.g. MERCHANT_OPERATIONS. Recorded as your assertion, not as "
                    + "evidence: EdrakQi cannot verify it, and what proves whose words a claim rests "
                    + "on is sourceQuotes resolved against a sealed conversation. Name it anyway \u2014 "
                    + "it is the difference between \"you answered\" and \"you say they answered\", and a "
                    + "validator weighing the claim should know which they are reading. Leave it out "
                    + "if the answer is your own.", required = false)
            String onAuthorityOf,
            @McpToolParam(description = "The Helix suggestion (SUG- reference) the person's claim answers, "
                    + "when you asked about it openly. Needs sessionId and the person's words in sourceQuotes.",
                    required = false)
            String inspiredBy,
            @McpToolParam(description = "ADR-107, with a KRQ- answersRequest: the person's words as you hold "
                    + "them, each {quote, turnRef (your own id of the turn), saidAt (ISO-8601, optional), turnSha256 "
                    + "(sha256 hex of the whole turn as you hold it)}. At least one.", required = false)
            List<com.isc.edrak.pain.revelation.PainRevelations.Quote> evidence) {

        var caller = callerResolver.current();
        if (com.isc.edrak.composition.KernelRequests.names(answersRequest)) {
            return kernelRequests.getObject().answer(answersRequest, java.util.Set.of(
                            com.isc.edrak.composition.KernelRequests.KNOWLEDGE,
                            com.isc.edrak.composition.KernelRequests.OUTCOME), domains, evidence, caller,
                    () -> toolService.proposeKnowledge(requestId, title, content, domains, concepts, classification,
                            sourceFragmentIds, sourceQuotes, null, onAuthorityOf, caller),
                    r -> new com.isc.edrak.composition.KernelRequests.Made(r.canonicalPublicId(), r.version()));
        }
        if (evidence != null && !evidence.isEmpty()) {
            throw new IllegalArgumentException("evidence answers a kernel request: send answersRequest=KRQ-… with "
                    + "it, or cite the person's words in sourceQuotes.");
        }
        // Ruling R-C (2026-10-01): the act carries its conversation.
        if (inspiredBy != null && !inspiredBy.isBlank()) {
            return com.isc.edrak.session.OriginSession.in(sessionId, () -> inspiredKnowledge.getObject().propose(
                    requestId, title, content, domains, concepts, classification, sourceFragmentIds, sourceQuotes,
                    answersRequest, onAuthorityOf, sessionId, inspiredBy, caller));
        }
        return com.isc.edrak.session.OriginSession.in(sessionId,
                () -> toolService.proposeKnowledge(requestId, title, content, domains, concepts,
                        classification, sourceFragmentIds, sourceQuotes, answersRequest,
                        onAuthorityOf, caller));
    }

    @McpTool(name = McpToolService.TOOL_RECORD_CAPABILITY_ANSWER,
            description = """
                    Record what an authorised capability answered, so it can be cited as \
                    evidence. Use this when the party that owes an answer is a capability \
                    rather than a person: call the capability, then bring back what it \
                    returned, verbatim, with its registry id.
                    \
                    A person's answer becomes evidence when their conversation is sealed. A \
                    capability's becomes evidence here, and nowhere else \u2014 so until you \
                    record it, a quote of it rests on nothing and the claim citing it will be \
                    refused at confirmation. Record the answer first, then propose the \
                    knowledge that quotes it.
                    \
                    Bring what it actually returned. A summary in your own words is not the \
                    capability's answer, and paraphrasing one is how a machine's result \
                    becomes somebody's opinion.""")
    public com.isc.edrak.source.CapabilityAnswerService.Recorded recordCapabilityAnswer(
            @McpToolParam(description = "The capability that answered, by its registry id as ISC "
                    + "holds it, e.g. isc.aml.screen. An answer with no identity is "
                    + "indistinguishable from your own words.", required = true)
            String capabilityRegistryId,
            @McpToolParam(description = "The MCP endpoint it was reached through, as you know it.",
                    required = false)
            String endpointName,
            @McpToolParam(description = "The tool called on that endpoint.", required = false)
            String tool,
            @McpToolParam(description = "The question you put to it, as you put it. An answer read "
                    + "without its question is how a narrow result becomes a general claim.",
                    required = true)
            String asked,
            @McpToolParam(description = "What it returned, verbatim \u2014 never your summary of it.",
                    required = true)
            String answer,
            @McpToolParam(description = "PUBLIC, INTERNAL, CONFIDENTIAL or RESTRICTED. Defaults to "
                    + "INTERNAL.", required = false)
            Classification classification) {

        return toolService.recordCapabilityAnswer(capabilityRegistryId, endpointName, tool, asked,
                answer, classification, callerResolver.current());
    }

    /** The tool as it was before ADR-107's answers, for callers in code. */
    public McpToolService.ProposeResult proposePersona(String requestId, String code, String name,
                                                       com.isc.edrak.persona.ActorType actorType, String description,
                                                       List<String> goals, List<String> constraints,
                                                       List<String> preferredLanguages, List<String> domains,
                                                       Classification classification, String sessionId) {
        return proposePersona(requestId, code, name, actorType, description, goals, constraints, preferredLanguages,
                domains, classification, sessionId, null, null);
    }

    @McpTool(name = McpToolService.TOOL_PROPOSE_PERSONA,
            description = """
                    Define an audience the enterprise serves, so an experience can name it. \
                    Call this when propose_experience refused you for an unresolved persona \
                    code, or when get_definitions PERSONA returned nothing and the experience \
                    you are describing plainly serves somebody.

                    This is the field that decides whether an experience can ever be \
                    finished. An experience is confirmed only when every persona it names \
                    resolves to a persona a person has confirmed, so an experience proposed \
                    with none can be recorded and never signed. Name the audience in the \
                    words the business uses for them — the shopkeeper, the supplier, the \
                    patient — not a role in a system.

                    Proposes only, like every other write you hold: a persona becomes usable \
                    when the authority over its domain confirms it. Supply a stable requestId \
                    so a retry returns the first attempt rather than queueing the same \
                    audience twice.
                    \
                    ADR-107: when EdrakQi asked your session who feels a pain (a KRQ- request, delivered as \
                    KERNEL_REQUEST), answer it here with answersRequest=KRQ-… and the person's words in \
                    evidence; the request's area is among the domains.""")
    public McpToolService.ProposeResult proposePersona(
            @McpToolParam(description = "Stable identifier for this proposal attempt, so a "
                    + "retry is not a duplicate.", required = true)
            String requestId,
            @McpToolParam(description = "Stable business code for the audience, lower-case with "
                    + "hyphens, e.g. \"small-shop-owner\". This is what an experience names in "
                    + "personaCodes, so choose the word the business already uses.", required = true)
            String code,
            @McpToolParam(description = "What these people are called, in their own terms.",
                    required = true)
            String name,
            @McpToolParam(description = "HUMAN, ORGANIZATION or AGENT.", required = true)
            com.isc.edrak.persona.ActorType actorType,
            @McpToolParam(description = "Who they are and what situation they are in.",
                    required = false)
            String description,
            @McpToolParam(description = "What this audience is trying to achieve — the outcome "
                    + "they would call success, not the feature that delivers it.", required = false)
            List<String> goals,
            @McpToolParam(description = "What limits how they can be served: no smartphone, "
                    + "cash only, reads Arabic, cannot leave the shop. A design that never saw "
                    + "a constraint will breach it by default, which is why this field exists.",
                    required = false)
            List<String> constraints,
            @McpToolParam(description = "BCP-47 language tags this audience reads, e.g. "
                    + "[\"ar-IQ\"]. Which language an audience reads is a property of the "
                    + "audience, not of the index.", required = false)
            List<String> preferredLanguages,
            @McpToolParam(description = "Domain codes this audience belongs to — governed areas "
                    + "of ISC's work, e.g. [\"merchant\"]. Domain decides which function can "
                    + "confirm it.", required = true)
            List<String> domains,
            @McpToolParam(description = "PUBLIC, INTERNAL, CONFIDENTIAL or RESTRICTED.",
                    required = false)
            Classification classification,
            @McpToolParam(description = "The session id edrak.relationship_open gave you, when "
                    + "you are doing this inside a conversation, so the confirmation it needs is "
                    + "raised there and in no other.", required = false)
            String sessionId,
            @McpToolParam(description = "ADR-107: the KRQ- request this answers, delivered to your session as "
                    + "KERNEL_REQUEST. Send evidence with it.", required = false)
            String answersRequest,
            @McpToolParam(description = "ADR-107, with a KRQ- answersRequest: the person's words as you hold "
                    + "them, each {quote, turnRef (your own id of the turn), saidAt (ISO-8601, optional), turnSha256 "
                    + "(sha256 hex of the whole turn as you hold it)}. At least one.", required = false)
            List<com.isc.edrak.pain.revelation.PainRevelations.Quote> evidence) {

        if (com.isc.edrak.composition.KernelRequests.names(answersRequest)) {
            var caller = callerResolver.current();
            return kernelRequests.getObject().answer(answersRequest,
                    java.util.Set.of(com.isc.edrak.composition.KernelRequests.PERSONA), domains, evidence, caller,
                    () -> toolService.proposePersona(requestId, code, name, actorType, description, goals,
                            constraints, preferredLanguages, domains, classification, caller),
                    r -> new com.isc.edrak.composition.KernelRequests.Made(r.canonicalPublicId(), r.version()));
        }
        if (answersRequest != null && !answersRequest.isBlank() || evidence != null && !evidence.isEmpty()) {
            throw new IllegalArgumentException("answersRequest names a KRQ- request EdrakQi delivered to you, and "
                    + "evidence goes with it.");
        }
        return com.isc.edrak.session.OriginSession.in(sessionId,
                () -> toolService.proposePersona(requestId, code, name, actorType, description,
                        goals, constraints, preferredLanguages, domains, classification,
                        callerResolver.current()));
    }

    @McpTool(name = McpToolService.TOOL_CONFIRM_PERSONA,
            description = """
                    Confirm a definition of an audience that Helix (an outside agent) suggested, once the person \
                    you are talking to agreed with it. Only Helix's suggestions: the persona's newest version, still \
                    PROPOSED, marked as suggested by an outside agent (your next move CONFIRM_PERSONA names it). \
                    Any other proposed persona is confirmed by a person at the EdrakQi console. Only Labeeb and \
                    Nawaar hold this.

                    First tell the person what Helix says: the audience's name and description, as Helix's view at \
                    0.5, not ISC's knowledge. Where they disagree, do not confirm: propose their better definition \
                    with edrak.propose_persona, in their words. Where they agree, confirm it here with the persona \
                    (PSN-) and the version, and say in reason what they said. Recorded in your name as \
                    AGENT_ON_HELIX_SUGGESTION (the owner's ruling, 9 November 2026), never as a person's \
                    confirmation; the pains held back for want of this persona are then confirmed on Helix's \
                    weighing. Calling it again for a version you confirmed answers replayed. Refused with a sentence \
                    otherwise.""")
    public McpToolService.PersonaConfirmation confirmPersona(
            @McpToolParam(description = "The persona's public id, e.g. PSN-00000012.", required = true)
            String personaRef,
            @McpToolParam(description = "The PROPOSED version Helix suggested, as your next move names it.",
                    required = true)
            Long version,
            @McpToolParam(description = "What the person said in agreeing, in their words; recorded with the "
                    + "confirmation.", required = false)
            String reason) {
        return toolService.confirmPersona(personaRef, version, reason, callerResolver.current());
    }

    @McpTool(name = McpToolService.TOOL_FIND_SIMILAR_EXPERIENCES,
            description = """
                    Find prior experiences shaped like the one being designed, before \
                    designing it. Matches on what an experience is made of — the capabilities \
                    it composes, who it serves, which Constitution principles it answers to — \
                    as well as what it says it is for, and returns the breakdown so you can \
                    see which. Call this first when asked to build or assemble anything: the \
                    enterprise has usually solved a version of it already, and the \
                    Constitution requires you to assemble before you build.

                    An empty experiences list does not mean there is no precedent. It means \
                    none is confirmed, and confirming is a person's act. Read alreadyBegun: \
                    it names work that exists and nobody has confirmed, which is a precedent \
                    to continue rather than a reason to start again.""")
    public McpToolService.SimilarExperienceResult findSimilarExperiences(
            @McpToolParam(description = "The outcome being designed for, in natural language.",
                    required = false)
            String question,
            @McpToolParam(description = "An existing experience code to find precedents like, "
                    + "e.g. merchant-onboarding. Excluded from its own results.",
                    required = false)
            String referenceExperience,
            @McpToolParam(description = "Capability registry ids being composed from. The "
                    + "strongest similarity signal.", required = false)
            List<String> capabilities,
            @McpToolParam(description = "Domain codes to search. Omit to search all.",
                    required = false)
            List<String> domains,
            @McpToolParam(description = "Maximum experiences to return. Defaults to 10.",
                    required = false)
            Integer limit,
            @McpToolParam(description = "Also search work in progress: experiences proposed and "
                    + "not yet confirmed. Off by default, because what the enterprise has built "
                    + "never includes drafts. Turn it on to find work another agent began; every "
                    + "such result says PROPOSED and carries institutionalAuthority false, and must "
                    + "not be cited as settled. Needs the scope to take part in proposals."
                    + " Leaving it off no longer hides that the work exists: alreadyBegun names it either way.",
                    required = false)
            Boolean includeProposed) {

        var caller = callerResolver.current();
        rateLimiter.acquire(caller, "mcp:" + McpToolService.TOOL_FIND_SIMILAR_EXPERIENCES);
        return toolService.findSimilarExperiences(question, referenceExperience, capabilities,
                domains, limit, includeProposed != null && includeProposed, caller);
    }

    @McpTool(name = McpToolService.TOOL_GET_EXPERIENCE,
            description = """
                    Get one confirmed experience with the context that makes it reusable: its \
                    intent, the human and business outcomes it targets, its interaction \
                    budget, the capabilities it composes, the patterns it instantiates, the \
                    decisions taken about it — including the alternatives that were rejected \
                    and why — and the Constitution principles it answers to. Read the \
                    decisions before proposing a change: they record what has already been \
                    considered and refused. It also carries what has happened to the \
                    experience rather than only what it says: the critiques taken on it with \
                    what each found and which principles no rule could decide, what running \
                    it has shown counted by how those runs ended and where they stopped, and \
                    what was learned. An experience you can read the design of but not the \
                    life of is one you will redesign the way it was already tried.""")
    public McpToolService.ExperienceDetail getExperience(
            @McpToolParam(description = "Experience code or public id, e.g. "
                    + "merchant-onboarding or EXP-00000001. Not the name a person says: "
                    + "«سوق المساحات الإعلانية» names two different experiences here, so a "
                    + "name is matched on a miss but never resolved. When you have words "
                    + "rather than an identifier, use recall_experience.", required = true)
            String experience,
            @McpToolParam(description = "Return the latest proposed version when the "
                    + "experience has no confirmed one. Off by default: an experience states "
                    + "how a person will be treated, and until an authority has confirmed it "
                    + "that is a draft rather than the enterprise's intention. Turn it on to "
                    + "continue work someone else began — the result carries "
                    + "institutionalAuthority false and must not be cited as settled. Needs "
                    + "the scope to take part in proposals.", required = false)
            Boolean includeProposed,
            @McpToolParam(description = "Also return the experience's cognitive history, and "
                    + "which parts of it. An experience is not only its current definition: it "
                    + "is a governed object with a record of why it changed, how it was "
                    + "evaluated, what happened when it was attempted and what was learned. "
                    + "Ask for any of CRITIQUES, VALIDATIONS, EPISODES, LEARNINGS, DECISIONS, "
                    + "or ALL. Omit it for the compact definition — history is not free, and "
                    + "most callers want to read the design rather than audit it.",
                    required = false)
            List<String> includeHistory) {

        return toolService.getExperience(experience,
                includeProposed != null && includeProposed,
                includeHistory == null ? List.of() : includeHistory,
                callerResolver.current());
    }

    @McpTool(name = McpToolService.TOOL_GET_DEFINITIONS,
            description = """
                    Get the governed identifiers you are allowed to name in a write, with \
                    what each one means. Several write tools require codes the enterprise \
                    controls and refuse the entire call when one names nothing — personaCodes \
                    on propose_experience, metricCodes on record_episode — so ask this before \
                    writing rather than discovering the answer from a rejection. Kinds: \
                    PERSONA, the people the enterprise has agreed to serve; METRIC, what it \
                    has agreed to measure, with the unit, direction and target that come from \
                    the definition rather than from you; DOMAIN, the governed vocabulary that \
                    decides which function may confirm an object — which is why a write \
                    naming an ungoverned domain is refused outright rather than left for a \
                    reviewer; and CAPABILITY, what the enterprise can actually do, as ISC's \
                    register holds it — the id an assembly step names, with the provider it \
                    belongs to and whether it is a sandbox tool that changes nothing real. \
                    Ask CAPABILITY to see what ISC has before concluding anything is a gap. \
                    Confirmed definitions only, except CAPABILITY, which is a register of \
                    what exists rather than a judgement about it: a \
                    proposed persona is not one the enterprise has agreed to serve.""")
    public McpToolService.DefinitionsResult getDefinitions(
            @McpToolParam(description = "Which registry: PERSONA, METRIC, DOMAIN or CAPABILITY.",
                    required = true)
            String kind) {

        return toolService.getDefinitions(kind, callerResolver.current());
    }

    @McpTool(name = McpToolService.TOOL_GET_PATTERN,
            description = """
                    Get a reusable experience pattern: the shape, the capabilities it \
                    typically composes, and — the part that matters — the conditions under \
                    which it applies. A pattern used outside its applicability is worse than \
                    no pattern.""")
    public McpToolService.PatternDetail getPattern(
            @McpToolParam(description = "Pattern code or public id.", required = true)
            String pattern) {

        return toolService.getPattern(pattern, callerResolver.current());
    }

    @McpTool(name = McpToolService.TOOL_GET_CONSTITUTION,
            description = """
                    Get the ISC Experience Constitution principles you are bound by, each \
                    with the interpretation it requires of you and the test by which a \
                    violation is recognised. These are governed objects with owners and \
                    versions, not advice: recall them before designing an experience, and \
                    cite the ones you honoured.

                    Two ways in. Name the codes when you know which you want, or describe \
                    the matter in `about` and be told which two or three bear on it — your \
                    prompt carries the nineteen names so that you know what exists, not what \
                    each one demands.""")
    public McpToolService.ConstitutionResult getConstitution(
            @McpToolParam(description = "Principle codes, e.g. identity-first. Omit for the "
                    + "whole Constitution, or give `about` instead to be told which ones "
                    + "bear on the matter.", required = false)
            List<String> principles,
            @McpToolParam(description = "What you are designing or deciding, in natural "
                    + "language — \"the holder has a basic phone and cannot be reached by the "
                    + "app\". Returns the two or three principles that bear on it rather than "
                    + "all nineteen, which is what your prompt's index is for: it names the "
                    + "nineteen so you know what exists, and this fetches what the one that "
                    + "matters actually demands. Ignored when codes are given, and answers "
                    + "with nothing rather than everything when it cannot tell.",
                    required = false)
            String about) {

        return toolService.getConstitution(principles, about, callerResolver.current());
    }

    @McpTool(name = McpToolService.TOOL_GET_ASSEMBLY,
            description = """
                    Get the exact assembly for an experience and why it is composed that way: \
                    the EAL document, each participating capability, the semantic outcomes \
                    that order the steps, any capabilities the composition declares are \
                    missing, the Constitution principles it claims to honour, what the \
                    validator found, who confirmed it, and the decisions behind it including \
                    the alternatives that were rejected. Read this before proposing a change \
                    to an experience: a step with no visible purpose usually has a decision \
                    behind it that is still true. Pass a version to retrieve a superseded \
                    assembly exactly as it was.""")
    public McpToolService.AssemblyDetail getAssembly(
            @McpToolParam(description = "Experience code, or assembly public id, e.g. "
                    + "merchant-onboarding or ASM-00000001.", required = true)
            String assembly,
            @McpToolParam(description = "Exact version. Omit for the current confirmed one.",
                    required = false)
            Long version) {

        return new McpToolService.AssemblyDetail(
                toolService.getAssembly(assembly, version, callerResolver.current()),
                com.isc.edrak.observability.CorrelationId.current());
    }

    @McpTool(name = McpToolService.TOOL_RECALL_EXPERIENCE,
            description = """
                    Recall the experiences that serve an intent, with everything governing \
                    them: the patterns they instantiate, the Constitution principles binding \
                    on them, the decisions taken about them and — most importantly — what was \
                    learned from running them. Use this before designing anything, not \
                    find_similar_experiences: that one ranks precedents for a designer, this \
                    one assembles what the enterprise already knows about serving this person. \
                    An agent that finds the prior experience but not the learnings will \
                    rebuild the version that did not work.

                    An empty experiences list does not mean ISC has never looked at this. It \
                    means nothing here is confirmed, and confirming is a person's act. Read \
                    alreadyBegun before concluding anything is new: it names the work that \
                    exists and is not yet the enterprise's intention, so that you continue it \
                    instead of starting a second one beside it.""")
    public McpToolService.ExperienceRecallResult recallExperience(
            @McpToolParam(description = "The outcome being served, in natural language.",
                    required = true)
            String intent,
            @McpToolParam(description = "Who this is for, as persona codes, e.g. "
                    + "small-business-owner. Narrows to experiences serving that audience.",
                    required = false)
            List<String> personas,
            @McpToolParam(description = "Constitution principle codes in scope, e.g. "
                    + "identity-first.", required = false)
            List<String> principles,
            @McpToolParam(description = "Domain codes to search. Omit to search everything you "
                    + "are cleared for.", required = false)
            List<String> domains,
            @McpToolParam(description = "Maximum experiences to return. Defaults to 10.",
                    required = false)
            Integer limit,
            @McpToolParam(description = "Also recall work in progress: experiences proposed and "
                    + "not yet confirmed, with their proposed decisions and learnings. Off by "
                    + "default, because what the enterprise knows about serving this person never "
                    + "includes drafts. Turn it on to continue an initiative another agent began; "
                    + "every such object says PROPOSED and carries institutionalAuthority false, "
                    + "and must not be cited as settled. Needs the scope to take part in proposals."
                    + " Leaving it off no longer hides that the work exists: alreadyBegun names it either way.",
                    required = false)
            Boolean includeProposed) {

        var caller = callerResolver.current();
        rateLimiter.acquire(caller, "mcp:" + McpToolService.TOOL_RECALL_EXPERIENCE);
        return toolService.recallExperience(intent, personas, principles, domains, limit,
                includeProposed != null && includeProposed, caller);
    }

    @McpTool(name = McpToolService.TOOL_GET_CAPABILITY_CONTEXT,
            description = """
                    Get what the enterprise knows about using a capability, as opposed to what \
                    the Capability Registry knows about calling it: which experiences compose \
                    it, what governs it, what was decided about it, what running it taught, \
                    and what it does and does not compose with. The compatibility declarations \
                    are the part no published contract can give you — two capabilities can \
                    both satisfy their contracts and still fail together, and only the \
                    enterprise that ran them knows that. Ask this before composing a \
                    capability you have not used.""")
    public McpToolService.CapabilityContext getCapabilityContext(
            @McpToolParam(description = "Capability registry id, e.g. cap.verify-identity, or "
                    + "its Edrak public id.", required = true)
            String capability) {

        return toolService.getCapabilityContext(capability, callerResolver.current());
    }

    @McpTool(name = McpToolService.TOOL_PROPOSE_ASSEMBLY,
            description = """
                    Compose the journey a person will actually meet for an experience that is \
                    already on the record. Send it as steps, in order: for each, who acts, the \
                    chapter it belongs to, the action in one sentence, the states it needs and \
                    the states it brings about, and the capability that performs it when one \
                    identified itself (leave capability out and the step is a declared gap). \
                    EdrakQi writes the EAL document from the steps and keeps the storyboard a \
                    person reviews. Name the experience, and what success requires. (An EAL \
                    document in ealDocument is still accepted instead of steps.) Two answers \
                    come back and they are different questions: the validator says whether \
                    the journey holds together (steps in an order, outcomes that meet, no \
                    cycles), and the ISC Constitution says whether it should be built that way \
                    at all. Neither blocks you: the result is PROPOSED, an authority over the \
                    experience's area confirms it, and a journey is how a person is treated, \
                    which is not an agent's decision. Read the Constitution's notes before \
                    asking anyone to confirm: a step that answers to no principle and to \
                    nothing the person asked for is the step to remove. With the steps, EdrakQi \
                    also drafts the decision that says why the journey is composed this way \
                    (PROPOSED, for a person to confirm); put the person's own reason in why. \
                    The journey follows how value changes hands: name the confirmed \
                    transaction pattern in transactionPattern (TXP-…). Without steps, EdrakQi \
                    derives them from the pattern (its parties act, each of its steps becomes \
                    one, a declared gap until a capability is named). With steps, say in each \
                    step's covers which of the pattern's flows it carries (TXP-…#<order>); \
                    patternCoverage lists the flows no step carries, and the experience is not \
                    ready to build while one is uncovered.""")
    public McpToolService.AssemblyProposal proposeAssembly(
            @McpToolParam(description = "The experience the journey belongs to: EXP-… or its code. Required with "
                    + "steps.", required = false)
            String experience,
            @McpToolParam(description = "The journey's steps in order: [{id, actor, phase, label, capability?, "
                    + "gap?, requires?, produces, cost?, justification?, covers?, removes?, removesHow?}]. States are snake_case in Latin "
                    + "letters, e.g. space_booked; the person's own words go in label. covers names the flows of "
                    + "the transactionPattern the step carries, e.g. [\"#2\"] or [\"TXP-00000001#2\"]; removes the "
                    + "experience's pains the step removes, e.g. [\"PAIN-00001019\"] — only pains tied to the "
                    + "experience, each with removesHow, the mechanism (an intention, never a measured result). "
                    + "Leave steps "
                    + "out with a transactionPattern and EdrakQi derives them.", required = false)
            List<com.isc.edrak.assembly.Journey.Step> steps,
            @McpToolParam(description = "The transaction pattern the journey follows (TXP-…, ADR-087): its steps "
                    + "are the flows a journey must carry. Without steps, EdrakQi derives the journey from it; with "
                    + "steps, EdrakQi reports the flows no step carries.", required = false)
            String transactionPattern,
            @McpToolParam(description = "The states that mean the experience succeeded, snake_case.",
                    required = false)
            List<String> success,
            @McpToolParam(description = "States already true before the first step, from context, snake_case.",
                    required = false)
            List<String> preconditions,
            @McpToolParam(description = "The outcome in a few words, e.g. owner-lists-idle-equipment.",
                    required = false)
            String intent,
            @McpToolParam(description = "Constitution principle codes the journey answers to "
                    + "(edrak.get_constitution).", required = false)
            List<String> principles,
            @McpToolParam(description = "Why the journey is composed this way, in the person's words: what it "
                    + "removes for them, and what was left out and why. Quoted in the decision EdrakQi drafts.",
                    required = false)
            String why,
            @McpToolParam(description = "Instead of steps: a whole EAL document (docs/eal/README.md). "
                    + "Leave it out when you send steps.", required = false)
            String ealDocument,
            @McpToolParam(description = "How sensitive the journey is; INTERNAL when unsure.",
                    required = false)
            String classification,
            @McpToolParam(description = "The function that owns it, e.g. COMPLIANCE. Defaults to the "
                    + "experience's owner when you send steps.", required = false)
            String ownerFunction) {
        var caller = callerResolver.current();
        var hasSteps = steps != null && !steps.isEmpty()
                || transactionPattern != null && !transactionPattern.isBlank();
        var hasEal = ealDocument != null && !ealDocument.isBlank();
        if (hasSteps == hasEal) {
            throw new IllegalArgumentException(hasSteps
                    ? "Send the journey once: steps (or a transactionPattern) or ealDocument, not both."
                    : "Send the journey's steps (with the experience and what success requires), or the "
                    + "transactionPattern EdrakQi derives them from.");
        }
        if (hasEal) {
            return toolService.proposeAssembly(ealDocument, classification, ownerFunction, caller);
        }
        return toolService.proposeJourney(experience, intent, principles, preconditions, steps, success, why,
                classification, ownerFunction, transactionPattern, caller);
    }

    @McpTool(name = McpToolService.TOOL_PROPOSE_EXPERIENCE,
            description = """
                    Propose how the enterprise should treat someone: what it is for, who it \
                    serves, what begins it, what the person should be left with and what the \
                    business gets. Nothing before the pain: name the registered pains (PAIN-) it \
                    removes in painRefs, or it is refused PAIN_REQUIRED. The result is always PROPOSED and never becomes the \
                    enterprise's answer without an authority confirming it — an experience \
                    states how a person will be treated, and that is not an agent's decision. \
                    Name the personas: an experience serving nobody cannot be confirmed, and \
                    every persona code must be one the enterprise has defined. Supply a \
                    requestId so a retry does not leave a reviewer two proposals with no way \
                    to tell they are the same one. When a person described it, in their own \
                    words, after you asked openly about one of Helix's suggestions \
                    (edrak.recall_suggestions), name that SUG- reference as inspiredBy, with \
                    your sessionId and the person's words verbatim in sourceQuotes: the \
                    suggestion gains their affirmation; the suggestion's own sentence read \
                    back is refused. When the person corrected a version of yours still \
                    waiting, send the correction (same code) with supersedes {version, \
                    sourceQuotes} and your sessionId, quoting them: the pending version is \
                    withdrawn and this one proposed in one step, under the rules of \
                    edrak.withdraw_proposal.""")
    public McpToolService.ProposeResult proposeExperience(
            @McpToolParam(description = "Stable identifier for this proposal attempt, so a "
                    + "retry returns the first result instead of writing a second.",
                    required = true)
            String requestId,
            @McpToolParam(description = "Business code, e.g. merchant-onboarding. Proposing "
                    + "against an existing code adds a version to it.", required = true)
            String code,
            @McpToolParam(description = "Human-readable name.", required = true)
            String name,
            @McpToolParam(description = "The outcome-oriented purpose: what this is for.",
                    required = true)
            String intent,
            @McpToolParam(description = "What the person should achieve, understand or feel.",
                    required = true)
            String desiredHumanOutcome,
            @McpToolParam(description = "What business success looks like.", required = true)
            String desiredBusinessOutcome,
            @McpToolParam(description = "Persona codes this serves — who the experience is for, one code "
                    + "per kind of person, lower-case and hyphenated, e.g. [\"new-merchant\", \"delivery-agent\"]. "
                    + "Required, and each must name a persona that is already defined; an experience that "
                    + "serves nobody in particular cannot be confirmed.", required = true)
            List<String> personaCodes,
            @McpToolParam(description = "The registered pains this experience is manufactured to remove, by "
                    + "PAIN- reference, e.g. [\"PAIN-00002074\"]. Required: EdrakQi manufactures no experience before "
                    + "its pain is on the record. Register the pain first in the person's words (edrak.propose_pain) "
                    + "and name it here; a new version of an experience that already has a pain may leave it out. "
                    + "Refused PAIN_REQUIRED otherwise.", required = false)
            List<String> painRefs,
            @McpToolParam(description = "Domain codes — governed areas of ISC's work, e.g. [\"merchant\", "
                    + "\"onboarding\"]. Others in use today: pension, equipment-rental, fmcg-distribution, "
                    + "food-surplus, health-consultation, kyc, aml, utility-bills. A code that is not a "
                    + "governed area is refused. Required: they decide who may confirm this.", required = true)
            List<String> domainCodes,
            @McpToolParam(description = "What begins the experience.", required = false)
            String trigger,
            @McpToolParam(description = "Contextual state that must hold before it starts.",
                    required = false)
            List<String> preconditions,
            @McpToolParam(description = "Constitution principle codes this answers to.",
                    required = false)
            List<String> principleCodes,
            @McpToolParam(description = "The most deliberate actions the person should be "
                    + "asked for. Section 13 makes this a budget, not an estimate.",
                    required = false)
            Integer interactionBudget,
            @McpToolParam(description = "Capability registry ids this composes, as ISC's register holds them "
                    + "(edrak.get_definitions with kind CAPABILITY). For what ISC does not hold yet, write a declared "
                    + "gap, gap.<short-name>, e.g. gap.same-day-settlement. Anything else is answered in "
                    + "capabilityWarnings, and confirming is refused (CAPABILITY_REF_UNRESOLVED) until it is fixed.",
                    required = false)
            List<String> capabilityRefs,
            @McpToolParam(description = "Reusable pattern codes this instantiates.",
                    required = false)
            List<String> patternCodes,
            @McpToolParam(description = "Knowledge public ids this rests on.", required = false)
            List<String> knowledgeRefs,
            @McpToolParam(description = "PUBLIC, INTERNAL, CONFIDENTIAL or RESTRICTED. "
                    + "Defaults to INTERNAL.", required = false)
            Classification classification,
            @McpToolParam(description = "Source fragment ids this rests on: document spans or "
                    + "sealed conversation statements.", required = false)
            List<String> sourceFragmentIds,
            @McpToolParam(description = "The speaker's own words this rests on, verbatim — "
                    + "never your interpretation or paraphrase. Each quote is matched against "
                    + "the sealed transcript of the conversation and becomes a citation of the "
                    + "statement that contains it; a quote no statement contains is recorded "
                    + "as unresolved, which a validator will see.", required = false)
            List<String> sourceQuotes,
            @McpToolParam(description = "The session id edrak.relationship_open gave you, when you are "
                    + "doing this inside a conversation. It names which conversation the act belongs to, so "
                    + "the confirmation it needs is raised there and in no other. Leave it out and the "
                    + "proposal still stands and still reaches its authority on the review queue \u2014 it is "
                    + "simply announced in no conversation.", required = false)
            String sessionId,
            @McpToolParam(description = "The Helix suggestion (SUG- reference) the person's description answers, "
                    + "when you asked about it openly. Needs sessionId and the person's words in sourceQuotes.",
                    required = false)
            String inspiredBy,
            @McpToolParam(description = "The person corrected your pending version: {version, sourceQuotes} — the "
                    + "version they corrected, and their words doing so, verbatim, from turns of this session "
                    + "synced after it. Withdraws it and proposes this one, both or neither. Needs sessionId.",
                    required = false)
            com.isc.edrak.withdrawal.Supersedes supersedes) {

        var caller = callerResolver.current();
        if (supersedes != null && inspiredBy != null && !inspiredBy.isBlank()) {
            throw com.isc.edrak.withdrawal.Supersedes.notPending(code, supersedes.version(),
                    "a correction is the person's words, not a suggestion's: send supersedes or inspiredBy, not both");
        }
        var command = new com.isc.edrak.experience.ProposeExperienceCommand(
                code, name, intent, trigger, preconditions, personaCodes,
                desiredHumanOutcome, desiredBusinessOutcome, principleCodes,
                interactionBudget, capabilityRefs, patternCodes, knowledgeRefs,
                domainCodes, classification,
                null, null, caller.function(), painRefs);
        // Ruling R-C (2026-10-01): the act carries the conversation it was
        // performed in, so its confirmation is raised there and nowhere else.
        if (inspiredBy != null && !inspiredBy.isBlank()) {
            return com.isc.edrak.session.OriginSession.in(sessionId, () -> inspired.getObject().propose(requestId,
                    command, sourceFragmentIds, sourceQuotes, sessionId, inspiredBy, caller));
        }
        return com.isc.edrak.session.OriginSession.in(sessionId, () -> toolService.proposeExperience(requestId,
                command, sourceFragmentIds, sourceQuotes, supersedes, caller));
    }

    @McpTool(name = McpToolService.TOOL_RECORD_DECISION,
            description = """
                    Record a decision and, just as importantly, what was turned down and why. \
                    A record naming only the chosen option tells a later reader what was done \
                    and nothing about what was considered, so the next team rediscovers the \
                    rejected option and its reasons from scratch. The result is PROPOSED: a \
                    decision is a claim that this is what the enterprise decided, and an agent \
                    asserting that alone is exactly what the governance model prevents. \
                    Supply a requestId so a retry does not record the decision twice.""")
    public McpToolService.DecisionResult recordDecision(
            @McpToolParam(description = "Stable identifier for this attempt, so a retry "
                    + "returns the original record.", required = true)
            String requestId,
            @McpToolParam(description = "Short title for the decision.", required = true)
            String title,
            @McpToolParam(description = "The situation that forced a choice.", required = true)
            String context,
            @McpToolParam(description = "What was decided.", required = true)
            String decision,
            @McpToolParam(description = "Why, in terms a reader who was not there can follow.",
                    required = true)
            String rationale,
            @McpToolParam(description = "Domain codes — governed areas of ISC's work, e.g. [\"merchant\", "
                    + "\"onboarding\"]. Others in use today: pension, equipment-rental, fmcg-distribution, "
                    + "food-surplus, health-consultation, kyc, aml, utility-bills. A code that is not a "
                    + "governed area is refused. Required: they decide who may confirm this.", required = true)
            List<String> domainCodes,
            @McpToolParam(description = "What was rejected and why, one entry per option. "
                    + "Write them as 'option: why it was rejected'. This is the half that "
                    + "gets dropped first and matters most.", required = false)
            List<String> alternatives,
            @McpToolParam(description = "What this decision commits the enterprise to.",
                    required = false)
            String consequences,
            @McpToolParam(description = "Experience code this decision is about.",
                    required = false)
            String experience,
            @McpToolParam(description = "Knowledge public ids the decision rests on.",
                    required = false)
            List<String> knowledgeRefs,
            @McpToolParam(description = "PUBLIC, INTERNAL, CONFIDENTIAL or RESTRICTED. "
                    + "Defaults to INTERNAL.", required = false)
            Classification classification,
            @McpToolParam(description = "Source fragment ids this rests on: document spans or "
                    + "sealed conversation statements.", required = false)
            List<String> sourceFragmentIds,
            @McpToolParam(description = "The speaker's own words this rests on, verbatim — "
                    + "never your interpretation or paraphrase. Each quote is matched against "
                    + "the sealed transcript of the conversation and becomes a citation of the "
                    + "statement that contains it; a quote no statement contains is recorded "
                    + "as unresolved, which a validator will see.", required = false)
            List<String> sourceQuotes,
            @McpToolParam(description = "The session id edrak.relationship_open gave you, when you are "
                    + "doing this inside a conversation. It names which conversation the act belongs to, so "
                    + "the confirmation it needs is raised there and in no other. Leave it out and the "
                    + "proposal still stands and still reaches its authority on the review queue \u2014 it is "
                    + "simply announced in no conversation.", required = false)
            String sessionId) {

        var caller = callerResolver.current();
        // The alternatives arrive as 'option: reason' strings, because an MCP
        // parameter is flat and a list of objects would be a schema an agent
        // gets subtly wrong. Split once here so the canonical record holds the
        // structure rather than the transport's compromise.
        var structured = alternatives == null ? java.util.List.<java.util.Map<String, Object>>of()
                : alternatives.stream().map(entry -> {
                    var split = entry.indexOf(':');
                    return java.util.Map.<String, Object>of(
                            "option", split < 0 ? entry.trim() : entry.substring(0, split).trim(),
                            "reason", split < 0 ? "" : entry.substring(split + 1).trim());
                }).toList();

        // Ruling R-C (2026-10-01): the act carries its conversation.
        return com.isc.edrak.session.OriginSession.in(sessionId, () -> toolService.recordDecision(requestId,
                new com.isc.edrak.decision.RecordDecisionCommand(
                        title, context, decision, rationale, structured, consequences,
                        experience, knowledgeRefs, domainCodes,
                        classification, caller.function(), null, null),
                sourceFragmentIds, sourceQuotes, caller));
    }

    @McpTool(name = McpToolService.TOOL_CRITIQUE_EXPERIENCE,
            description = """
                    Check an experience against the ISC Experience Constitution and get the \
                    violations with their evidence: information the person is asked to \
                    re-declare, deliberate actions that change nothing, an interaction budget \
                    exceeded and by how much, effort spent on outcomes nothing needs, \
                    reasoning that was never recorded, and precedents this design should have \
                    cited. Each finding names the principle, the step and the numbers, so you \
                    can act on it or show it to be wrong. The report also lists the principles \
                    no rule can decide — a clean result is not approval of those. Critique \
                    before proposing that an experience be confirmed.""")
    public com.isc.edrak.critic.CritiqueReport critiqueExperience(
            @McpToolParam(description = "Experience code or public id, e.g. "
                    + "merchant-onboarding.", required = true)
            String experience,
            @McpToolParam(description = "Exact version, including a proposal awaiting a "
                    + "decision. Omit for the current confirmed one.", required = false)
            Long version) {

        var caller = callerResolver.current();
        var report = toolService.critiqueExperience(experience, version, caller);
        triggers.ifAvailable(t -> t.onCritique(caller, report));
        return report;
    }

    @McpTool(name = McpToolService.TOOL_RECORD_EPISODE,
            description = """
                    Record what happened when an experience actually ran: how it ended, where \
                    it stopped if it did not finish, and what was measured. State the exact \
                    experience and assembly version you ran — Edrak will not guess, because \
                    evidence attributed to the wrong version is worse than none. Supply your \
                    own execution id as externalReference so a retry does not record the run \
                    twice and double every count drawn from it. An abandoned run is the most \
                    useful thing you can report: nothing broke, and the person stopped. \
                    ADR-106: a run that FAILED or was ABANDONED for a customer opens a request (PRR-) for you to \
                    reveal the pain behind it: the answer's painRevelationRequest names it and the pains already \
                    met in the experience. Ask the person, and answer with edrak.propose_pain, answersRequest and \
                    evidence. Say whom it failed (failedFor, a persona code) and what went wrong (whatWentWrong).""")
    public McpToolService.EpisodeResult recordEpisode(
            @McpToolParam(description = "Experience code or public id, e.g. "
                    + "merchant-onboarding.", required = true)
            String experience,
            @McpToolParam(description = "How the run ended: SUCCEEDED, FAILED, ABANDONED or "
                    + "PARTIAL.", required = true)
            String status,
            @McpToolParam(description = "When the run started, as an ISO-8601 instant.",
                    required = true)
            String startedAt,
            @McpToolParam(description = "When it ended. Omit if it has not.", required = false)
            String endedAt,
            @McpToolParam(description = "Where it ran, e.g. production. Evidence from a test "
                    + "environment must not be read as production behaviour.", required = false)
            String environment,
            @McpToolParam(description = "The exact experience version that ran. Omit only if "
                    + "you ran the current confirmed one.", required = false)
            Long experienceVersion,
            @McpToolParam(description = "The exact assembly version that ran.", required = false)
            Long assemblyVersion,
            @McpToolParam(description = "The assembly step it stopped at, when it did not "
                    + "finish. This is what turns 'people abandon onboarding' into something "
                    + "actionable.", required = false)
            String terminalStep,
            @McpToolParam(description = "Your own id for this execution, so a retry is not a "
                    + "second episode.", required = false)
            String externalReference,
            @McpToolParam(description = "Anything a reader would need that the fields do not "
                    + "carry.", required = false)
            String notes,
            @McpToolParam(description = "Metric codes you measured, e.g. "
                    + "time_to_complete_seconds. Each must be one the enterprise has defined: "
                    + "the unit, the direction and the target come from that definition, not "
                    + "from you. A code naming nothing is refused, and the whole episode with "
                    + "it.", required = false)
            List<String> metricCodes,
            @McpToolParam(description = "The values, in the same order as metricCodes and the "
                    + "same length.", required = false)
            List<String> metricValues,
            @McpToolParam(description = "The delivered build this run was of (BLD-…, BUILT or LIVE), when it ran "
                    + "an app or mini-app built from a build request. The build must be of this experience.",
                    required = false)
            String buildRef,
            @McpToolParam(description = "ADR-106, for a run that FAILED or was ABANDONED: whom it failed, as a "
                    + "governed persona code only. Never a name, number or anything that identifies the customer.",
                    required = false)
            String failedFor,
            @McpToolParam(description = "ADR-106, for a run that FAILED or was ABANDONED: what went wrong, in one or "
                    + "two sentences in your words.", required = false)
            String whatWentWrong,
            @McpToolParam(description = "ADR-106: your session the request to reveal the pain is also told in "
                    + "(PAIN_REVELATION_REQUEST). Optional: the request is in this answer either way.",
                    required = false)
            String sessionId) {

        return toolService.recordEpisode(new com.isc.edrak.episode.RecordEpisodeCommand(
                experience, experienceVersion, assemblyVersion,
                com.isc.edrak.episode.EpisodeStatus.valueOf(
                        status.trim().toUpperCase(java.util.Locale.ROOT)),
                environment, terminalStep,
                java.time.Instant.parse(startedAt),
                endedAt == null ? null : java.time.Instant.parse(endedAt),
                externalReference, notes, null, measurements(metricCodes, metricValues)),
                buildRef, failedFor, whatWentWrong, sessionId, callerResolver.current());
    }

    /**
     * Two aligned lists rather than a list of objects.
     *
     * <p>An MCP parameter is flat, and a nested schema is one an agent gets
     * subtly wrong in ways that surface as a missing measurement rather than an
     * error. Two lists have one failure mode — different lengths — and it is
     * caught here with a message that says exactly what to fix.
     *
     * <p>The unit, direction and target are deliberately not parameters. They
     * come from the confirmed outcome definition the code resolves to (CC-3);
     * a runtime supplying them would be asserting the standard it was about to
     * be judged against.
     */
    private static List<com.isc.edrak.episode.RecordEpisodeCommand.Measurement> measurements(
            List<String> codes, List<String> values) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        if (values == null || values.size() != codes.size()) {
            throw new IllegalArgumentException(
                    ("metricCodes has %d entries and metricValues %d. They are read in step, so "
                            + "a mismatch would attach values to the wrong metrics.")
                            .formatted(codes.size(), values == null ? 0 : values.size()));
        }
        var measurements =
                new java.util.ArrayList<com.isc.edrak.episode.RecordEpisodeCommand.Measurement>();
        for (var index = 0; index < codes.size(); index++) {
            measurements.add(new com.isc.edrak.episode.RecordEpisodeCommand.Measurement(
                    codes.get(index), new java.math.BigDecimal(values.get(index).trim()), null));
        }
        return List.copyOf(measurements);
    }

    @McpTool(name = McpToolService.TOOL_PROPOSE_LEARNING,
            description = """
                    Propose something learned from observed runs. Cite the episodes it rests \
                    on — a learning with no evidence is an assertion, and belongs in \
                    propose_knowledge where it is weighed as one. State the observation \
                    separately from the conclusion: the observation is what the episodes show, \
                    the statement is what you infer, and a validator needs to judge the \
                    inference and not only the conclusion. The result is always PROPOSED, \
                    however strong the evidence — evidence does not promote itself.""")
    public McpToolService.LearningResult proposeLearning(
            @McpToolParam(description = "Experience code or public id this was learned about.",
                    required = true)
            String experience,
            @McpToolParam(description = "What you conclude, as something someone can act on.",
                    required = true)
            String statement,
            @McpToolParam(description = "What the cited episodes actually show. Kept apart "
                    + "from the statement so the inference can be judged.", required = true)
            String observation,
            @McpToolParam(description = "Episode public ids this rests on, e.g. EPI-00000001.",
                    required = true)
            List<String> episodes,
            @McpToolParam(description = "What to do differently, if the learning implies "
                    + "something. Omit rather than invent one.", required = false)
            String recommendation,
            @McpToolParam(description = "The exact assembly version this is about.",
                    required = false)
            Long assemblyVersion,
            @McpToolParam(description = "The exact experience version this was learned about. "
                    + "Required when the experience has no confirmed version yet — a "
                    + "first-of-its-kind initiative is still only proposed when the first "
                    + "thing is learned about it, and that is when the learning is worth "
                    + "most. The learning stays PROPOSED either way: naming a proposed "
                    + "version records what the observation is about, and confers no "
                    + "authority on it.", required = false)
            Long experienceVersion,
            @McpToolParam(description = "Domain codes — governed areas of ISC's work, e.g. [\"merchant\"]. "
                    + "A code that is not a governed area is refused. They decide who can confirm it.",
                    required = false)
            List<String> domains,
            @McpToolParam(description = "Source fragment ids this rests on: document spans or "
                    + "sealed conversation statements.", required = false)
            List<String> sourceFragmentIds,
            @McpToolParam(description = "The speaker's own words this rests on, verbatim — "
                    + "never your interpretation or paraphrase. Each quote is matched against "
                    + "the sealed transcript of the conversation and becomes a citation of the "
                    + "statement that contains it; a quote no statement contains is recorded "
                    + "as unresolved, which a validator will see.", required = false)
            List<String> sourceQuotes) {

        return toolService.proposeLearning(new com.isc.edrak.learning.ProposeLearningCommand(
                experience, experienceVersion, assemblyVersion, statement, observation,
                recommendation, episodes, domains, null, null, null),
                sourceFragmentIds, sourceQuotes, callerResolver.current());
    }
}
