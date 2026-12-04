package com.isc.edrak.mcp;

import com.isc.edrak.assembly.AssemblyExplanationService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.experience.ExperienceRecallService;
import com.isc.edrak.experience.SimilarExperienceQuery;
import com.isc.edrak.pattern.ExperiencePatternService;
import com.isc.edrak.recall.ExperienceContextAssembler;
import com.isc.edrak.recall.RecallResponse;
import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.knowledge.KnowledgeLifecycleService;
import com.isc.edrak.knowledge.KnowledgeQueryService;
import com.isc.edrak.knowledge.KnowledgeType;
import com.isc.edrak.knowledge.ProposeKnowledgeCommand;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.provenance.ObjectSourceRef;
import com.isc.edrak.provenance.ProvenanceService;
import com.isc.edrak.recall.RecallEngine;
import com.isc.edrak.recall.RecallQuery;
import com.isc.edrak.recall.RecallResponse;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.source.CapabilityAnswerService;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

/**
 * The behaviour behind the MCP tools (specification section 16).
 *
 * <p>Separate from the MCP adapter on purpose. Everything an agent can do
 * arrives here as an ordinary call with a resolved {@link CallerIdentity}, so
 * the governance rules are testable without speaking the protocol, and the REST
 * API and the MCP server cannot drift into enforcing different things. The
 * adapter's only job is to turn a tool invocation into one of these calls.
 *
 * <p>Section 16.2 sets the response contract, and it is the same contract the
 * rest of Edrak already keeps: every knowledge-bearing result carries canonical
 * ID and version, lifecycle, effective dates and authority; provenance is
 * reachable; conflicts and warnings are reported; nothing crosses a caller's
 * authorization; and write tools are idempotent.
 */
@Service
public class McpToolService {

    public static final String TOOL_RECALL = "edrak.recall";
    public static final String TOOL_RECALL_EXPERIENCE = "edrak.recall_experience";
    public static final String TOOL_GET_CONSTRAINTS = "edrak.get_constraints";
    public static final String TOOL_TRACE_PROVENANCE = "edrak.trace_provenance";
    public static final String TOOL_PROPOSE_KNOWLEDGE = "edrak.propose_knowledge";
    public static final String TOOL_FIND_SIMILAR_EXPERIENCES = "edrak.find_similar_experiences";
    public static final String TOOL_GET_EXPERIENCE = "edrak.get_experience";
    public static final String TOOL_GET_PATTERN = "edrak.get_pattern";
    public static final String TOOL_GET_CONSTITUTION = "edrak.get_constitution";
    public static final String TOOL_GET_ASSEMBLY = "edrak.get_assembly";
    public static final String TOOL_GET_CAPABILITY_CONTEXT = "edrak.get_capability_context";
    public static final String TOOL_PROPOSE_EXPERIENCE = "edrak.propose_experience";
    public static final String TOOL_RECORD_DECISION = "edrak.record_decision";
    public static final String TOOL_CRITIQUE_EXPERIENCE = "edrak.critique_experience";
    public static final String TOOL_PROPOSE_ASSEMBLY = "edrak.propose_assembly";
    public static final String TOOL_RECORD_EPISODE = "edrak.record_episode";
    public static final String TOOL_PROPOSE_LEARNING = "edrak.propose_learning";
    public static final String TOOL_GET_DEFINITIONS = "edrak.get_definitions";
    public static final String TOOL_PROPOSE_PERSONA = "edrak.propose_persona";
    /** ADR-103 amendment 1a: Labeeb or Nawaar confirms a definition Helix suggested, once the person agreed. */
    public static final String TOOL_CONFIRM_PERSONA = "edrak.confirm_persona";
    public static final String TOOL_RECORD_CAPABILITY_ANSWER = "edrak.record_capability_answer";

    static final String OBJECT_TOOL = "MCP_TOOL";

    /**
     * How many principles a by-meaning fetch returns. Three, because the
     * reasoning that moved the prompt to an index said "the two or three
     * principles that bear on a matter" — and because the point of the change
     * was to spend fewer tokens, not to spend them differently.
     */
    private static final int BEARING_MOST = 3;

    private final RecallEngine recallEngine;
    private final KnowledgeQueryService queryService;
    private final KnowledgeLifecycleService lifecycleService;
    private final ProvenanceService provenanceService;
    private final ValidationRecordRepository validationRepository;
    private final ContextEnvelopeService envelopeService;
    private final ExperienceRecallService experienceRecallService;
    /**
     * Optional on purpose: an instance without the outcome register still
     * answers every question it answered before, simply without the standing.
     */
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.outcome.OutcomeCompositionService> composition;
    /** The receiving dock, optional so the tool surface still stands if acquisition is absent. */
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.acquisition.AcquisitionRequestService> acquisitions;
    /** Refuses an answer from a conversation its question was never put to (ADR-065). */
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.acquisition.AcquisitionAnswerGate> answerGate;
    /** Where a capability's answer becomes evidence. */
    private final org.springframework.beans.factory.ObjectProvider<
            com.isc.edrak.source.CapabilityAnswerService> capabilityAnswers;
    private final ExperiencePatternService patternService;
    private final ConstitutionService constitutionService;
    private final ExperienceContextAssembler contextAssembler;
    private final AssemblyExplanationService explanationService;
    private final com.isc.edrak.assembly.AssemblyService assemblyService;
    private final com.isc.edrak.experience.ExperienceRepository experienceRepository;
    private final com.isc.edrak.experience.ExperienceVersionRepository experienceVersions;
    private final com.isc.edrak.review.StoryboardStore storyboards;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.opportunity.OpportunityEvidence> evidence;
    private final com.isc.edrak.critic.ExperienceCritic critic;
    private final com.isc.edrak.experience.ExperienceLifecycleService experienceLifecycle;
    private final com.isc.edrak.decision.DecisionService decisionService;
    private final com.isc.edrak.capabilitycontext.CapabilityReferenceRepository capabilityRepository;
    private final com.isc.edrak.capabilitycontext.CapabilityCompatibilityService compatibilityService;
    private final com.isc.edrak.episode.EpisodeService episodeService;
    private final com.isc.edrak.learning.LearningService learningService;
    private final com.isc.edrak.critic.CritiqueRepository critiqueRepository;
    private final com.isc.edrak.episode.EpisodeRepository episodeRepository;
    private final com.isc.edrak.domain.DomainRegistryService domainRegistry;
    private final com.isc.edrak.provenance.CitationService citations;
    private final ObjectProvenanceTracer tracer;
    private final com.isc.edrak.persona.PersonaService personaService;
    private final com.isc.edrak.constitution.ConstitutionRecallService constitutionRecall;
    private final com.isc.edrak.outcome.OutcomeDefinitionService outcomeService;
    private final ToolInvocationRepository invocationRepository;
    private final AuditService auditService;
    private final Clock clock;

    public McpToolService(RecallEngine recallEngine,
                          KnowledgeQueryService queryService,
                          KnowledgeLifecycleService lifecycleService,
                          ProvenanceService provenanceService,
                          ValidationRecordRepository validationRepository,
                          ContextEnvelopeService envelopeService,
                          ExperienceRecallService experienceRecallService,
                          ExperiencePatternService patternService,
                          ConstitutionService constitutionService,
                          ExperienceContextAssembler contextAssembler,
                          AssemblyExplanationService explanationService,
                          com.isc.edrak.critic.ExperienceCritic critic,
                          com.isc.edrak.experience.ExperienceLifecycleService experienceLifecycle,
                          com.isc.edrak.decision.DecisionService decisionService,
                          com.isc.edrak.capabilitycontext.CapabilityReferenceRepository capabilityRepository,
                          com.isc.edrak.capabilitycontext.CapabilityCompatibilityService compatibilityService,
                          com.isc.edrak.episode.EpisodeService episodeService,
                          com.isc.edrak.learning.LearningService learningService,
                          com.isc.edrak.critic.CritiqueRepository critiqueRepository,
                          com.isc.edrak.episode.EpisodeRepository episodeRepository,
                          com.isc.edrak.domain.DomainRegistryService domainRegistry,
                          com.isc.edrak.provenance.CitationService citations,
                          ObjectProvenanceTracer tracer,
                          com.isc.edrak.persona.PersonaService personaService,
                          com.isc.edrak.constitution.ConstitutionRecallService constitutionRecall,
                          com.isc.edrak.outcome.OutcomeDefinitionService outcomeService,
                          com.isc.edrak.assembly.AssemblyService assemblyService,
                          com.isc.edrak.experience.ExperienceRepository experienceRepository,
                          com.isc.edrak.experience.ExperienceVersionRepository experienceVersions,
                          com.isc.edrak.review.StoryboardStore storyboards,
                          org.springframework.beans.factory.ObjectProvider<com.isc.edrak.opportunity.OpportunityEvidence> evidence,
                          org.springframework.beans.factory.ObjectProvider<com.isc.edrak.outcome.OutcomeCompositionService> composition,
                          org.springframework.beans.factory.ObjectProvider<com.isc.edrak.acquisition.AcquisitionRequestService> acquisitions,
                          org.springframework.beans.factory.ObjectProvider<com.isc.edrak.acquisition.AcquisitionAnswerGate> answerGate,
                          org.springframework.beans.factory.ObjectProvider<
                                  com.isc.edrak.source.CapabilityAnswerService> capabilityAnswers,
                          ToolInvocationRepository invocationRepository,
                          AuditService auditService,
                          Clock clock) {
        this.recallEngine = recallEngine;
        this.queryService = queryService;
        this.lifecycleService = lifecycleService;
        this.provenanceService = provenanceService;
        this.validationRepository = validationRepository;
        this.envelopeService = envelopeService;
        this.experienceRecallService = experienceRecallService;
        this.assemblyService = assemblyService;
        this.experienceRepository = experienceRepository;
        this.experienceVersions = experienceVersions;
        this.storyboards = storyboards;
        this.evidence = evidence;
        this.composition = composition;
        this.acquisitions = acquisitions;
        this.answerGate = answerGate;
        this.capabilityAnswers = capabilityAnswers;
        this.patternService = patternService;
        this.constitutionService = constitutionService;
        this.contextAssembler = contextAssembler;
        this.explanationService = explanationService;
        this.critic = critic;
        this.experienceLifecycle = experienceLifecycle;
        this.decisionService = decisionService;
        this.capabilityRepository = capabilityRepository;
        this.compatibilityService = compatibilityService;
        this.episodeService = episodeService;
        this.learningService = learningService;
        this.critiqueRepository = critiqueRepository;
        this.episodeRepository = episodeRepository;
        this.domainRegistry = domainRegistry;
        this.citations = citations;
        this.tracer = tracer;
        this.personaService = personaService;
        this.constitutionRecall = constitutionRecall;
        this.outcomeService = outcomeService;
        this.invocationRepository = invocationRepository;
        this.auditService = auditService;
        this.clock = clock;
    }

    /**
     * {@code edrak.recall}: governed knowledge recall.
     *
     * <p>Wraps the M4 engine unchanged. The envelope of section 15.1 travels
     * with the result so the Hub can carry references into a conversation
     * instead of pasting content into a prompt.
     */
    @Transactional(readOnly = true)
    public RecallToolResult recall(String question, List<String> domains, Integer limit,
                                   boolean includeSuperseded, String conversationId,
                                   CallerIdentity caller) {
        return recall(question, domains, limit, includeSuperseded, false, conversationId, caller);
    }

    /** Recall that may also reach work in progress, for a caller entitled to it. */
    @Transactional(readOnly = true)
    public RecallToolResult recall(String question, List<String> domains, Integer limit,
                                   boolean includeSuperseded, boolean includeProposed,
                                   String conversationId, CallerIdentity caller) {
        var response = recallEngine.recall(
                new RecallQuery(question, domains, null, includeSuperseded, limit,
                        includeProposed), caller);
        var envelope = envelopeService.envelopeFor(
                response, conversationId, question, primaryDomain(domains));
        return new RecallToolResult(response, envelope, CorrelationId.current());
    }

    /**
     * {@code edrak.get_constraints}: what governs a domain.
     *
     * <p>Domain-scoped governed recall — confirmed, currently effective
     * knowledge in the named domains — now carrying the Constitution principles
     * binding on whatever experiences the question reached, in the
     * {@code constraints} array of section 11.2.
     *
     * <p>Still absent: capability incompatibility. "What may this capability
     * not be composed with" is a claim about what fails together, and assembly
     * memory records what was composed, not what went wrong when it ran — that
     * evidence is the episode and outcome model of M10. Returning governed
     * knowledge and confirmed principles is honest; inventing an
     * incompatibility model with nothing behind it would not be.
     *
     * <p><strong>The domain selects; the intent only focuses.</strong> This used
     * to pass the caller's intent through as the entire search question, which
     * made the tool worse the more honestly it was used: a caller who said what
     * they were designing — "an FMCG ordering and delivery experience" — matched
     * nothing and received no constraints, while the same call with the intent
     * omitted returned every governing rule in the domain. An agent must not
     * become less informed because it explained itself, and an empty list here
     * reads as "no ISC constraints apply", which is the most dangerous possible
     * answer to get wrong.
     *
     * <p>So the domain terms are always part of the question, and the intent is
     * added to them rather than replacing them. If a focused search still comes
     * back empty while the domains do hold constraints, the domain result is
     * returned instead, with a warning saying the focusing was dropped — the
     * caller learns their intent did not narrow anything, and still sees what
     * governs them.
     */
    @Transactional(readOnly = true)
    public RecallToolResult getConstraints(List<String> domains, String intent,
                                           String conversationId, CallerIdentity caller) {
        var domainQuestion = String.join(" ", domains) + " rules policies constraints requirements";
        var focused = intent != null && !intent.isBlank();
        var question = focused ? intent + " " + domainQuestion : domainQuestion;

        var response = recallEngine.recall(
                new RecallQuery(question, domains, null, false, null), caller);

        // Belt and braces. Adding the domain terms to the question is what
        // actually fixes this, and it holds even for an intent that is not
        // words; this net is for a scoring change that reintroduces the problem
        // some other way, and it is deliberately hard to trigger.
        if (focused && response.knowledge().isEmpty()) {
            var fallback = recallEngine.recall(
                    new RecallQuery(domainQuestion, domains, null, false, null), caller);
            if (!fallback.knowledge().isEmpty()) {
                response = withWarning(fallback,
                        ("Focusing on the stated intent excluded every constraint in %s, so the "
                                + "unfocused domain constraints are returned instead. They govern "
                                + "this domain whether or not they match the intent; rank them "
                                + "yourself.").formatted(domains));
                question = domainQuestion;
            }
        }

        var envelope = envelopeService.envelopeFor(
                response, conversationId, question, primaryDomain(domains));
        return new RecallToolResult(response, envelope, CorrelationId.current());
    }

    /** A recall response with one more warning on it, everything else untouched. */
    private RecallResponse withWarning(RecallResponse response, String warning) {
        var warnings = new java.util.ArrayList<>(response.warnings());
        warnings.add(warning);
        return new RecallResponse(
                response.queryId(), response.interpretedIntent(), response.answerability(),
                response.answerabilityEvidence(), response.knowledge(),
                response.experiences(), response.patterns(), response.decisions(),
                response.learnings(), response.constraints(), response.conflicts(),
                List.copyOf(warnings), response.grounding());
    }

    /**
     * {@code edrak.trace_provenance}: why does Edrak believe this?
     *
     * <p>Section 7's question, answered end to end for any governed object
     * (ADR-036): the object, the event that created it, the authority decisions
     * taken on it, the evidence it rests on — document spans or statements of a
     * sealed conversation — and what it refers to. The caller's clearance is
     * checked first, because a provenance trace is a read of the object it
     * describes.
     */
    @Transactional(readOnly = true)
    public ProvenanceTrace traceProvenance(String canonicalPublicId, Long version,
                                           CallerIdentity caller) {
        var trace = tracer.trace(canonicalPublicId, version, caller, CorrelationId.current());

        // Read path: see AuditService.recordRead.
        auditService.recordRead(caller, "TOOL_TRACE_PROVENANCE", OBJECT_TOOL,
                java.util.UUID.fromString(trace.canonicalId()), canonicalPublicId, trace.version(),
                ObjectProvenanceTracer.auditDetail(TOOL_TRACE_PROVENANCE, trace));
        return trace;
    }

    /**
     * {@code edrak.propose_knowledge}: create PROPOSED memory.
     *
     * <p>The only write an agent gets, and it creates a candidate, never truth
     * (ADR-004). Idempotent on {@code requestId}: a retried call returns the
     * proposal the first attempt created rather than putting the same claim in
     * the validation queue twice for a human to notice and reject (section
     * 16.2).
     */
    @Transactional
    public ProposeResult proposeKnowledge(String requestId, String title, String content,
                                          List<String> domains, List<String> concepts,
                                          Classification classification,
                                          List<String> sourceFragmentIds,
                                          CallerIdentity caller) {
        return proposeKnowledge(requestId, title, content, domains, concepts, classification,
                sourceFragmentIds, List.of(), caller);
    }

    /** The same, also citing the speaker's verbatim words (ADR-036). */
    @Transactional
    public ProposeResult proposeKnowledge(String requestId, String title, String content,
                                          List<String> domains, List<String> concepts,
                                          Classification classification,
                                          List<String> sourceFragmentIds, List<String> sourceQuotes,
                                          CallerIdentity caller) {
        return proposeKnowledge(requestId, title, content, domains, concepts, classification,
                sourceFragmentIds, sourceQuotes, null, null, caller);
    }

    /**
     * The same, answering a question EdrakQi asked.
     *
     * <p>The receiving dock. EdrakQi has been able to commission a gap since
     * ruling B and to address it to a party since ADR-050; it could never
     * <em>receive</em> the answer. Measured on a live instance on 4 October
     * 2026: 97 requests commissioned, 97 still OPEN, zero ever answered —
     * because the ask said "cite its id on the proposal that answers it" and no
     * tool had a field to cite it with. An agent following the instruction
     * exactly put the id in prose, where nothing read it.
     *
     * <p>{@code answersRequest} closes that. {@code onAuthorityOf} is the second
     * half and a different kind of thing: it is the carrier's <em>assertion</em>
     * of whose answer this is, recorded against the request so a validator can
     * see the difference between "Labeeb answered" and "Labeeb says Merchant
     * Operations answered". It is not evidence and is not treated as any —
     * what proves whose words a claim rests on is a citation resolved against a
     * sealed statement, which refuses an agent's own turn.
     */
    @Transactional
    public ProposeResult proposeKnowledge(String requestId, String title, String content,
                                          List<String> domains, List<String> concepts,
                                          Classification classification,
                                          List<String> sourceFragmentIds, List<String> sourceQuotes,
                                          String answersRequest, String onAuthorityOf,
                                          CallerIdentity caller) {
        requireProposeScope(caller);
        var session = com.isc.edrak.session.OriginSession.current();
        var payload = ToolReplay.hash(TOOL_PROPOSE_KNOWLEDGE, title, content, domains, concepts, classification,
                sourceFragmentIds, sourceQuotes, answersRequest, onAuthorityOf);
        var existing = ToolReplay.sameCall(invocationRepository.findByCallerSubjectAndToolNameAndRequestId(
                caller.subject(), TOOL_PROPOSE_KNOWLEDGE, requestId), requestId, session, payload);
        if (existing.isPresent()) {
            var replayed = existing.get();
            return new ProposeResult(replayed.getResultPublicId(), replayed.getResultVersion(),
                    "PROPOSED", true, replayed.getCorrelationId());
        }
        // Before anything is recorded: an answer to a question never put to
        // this conversation, about an experience it is not about, is refused
        // rather than filed as that experience's evidence (ADR-065).
        if (answersRequest != null && !answersRequest.isBlank()) {
            var gate = answerGate.getIfAvailable();
            if (gate != null) {
                gate.admit(answersRequest.trim(), session, caller);
            }
        }

        var proposed = lifecycleService.propose(new ProposeKnowledgeCommand(
                KnowledgeType.SEMANTIC,
                title,
                content,
                null,
                domains,
                concepts == null ? List.of() : concepts,
                classification,
                LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC),
                null,
                null,
                caller.function(),
                sourceFragmentIds == null ? List.of() : sourceFragmentIds), caller);

        // Fragment ids reach the version through the command; quotes are a
        // second citation path so a conversational proposal can rest on the
        // speaker's words before its session is sealed (ADR-036).
        if (sourceQuotes != null && !sourceQuotes.isEmpty()) {
            citations.cite(ObjectSourceRef.KNOWLEDGE_VERSION, proposed.getId(),
                    proposed.getEntry().getPublicId(), proposed.getVersion(),
                    List.of(), sourceQuotes, caller);
        }

        invocationRepository.save(new ToolInvocation(
                requestId, TOOL_PROPOSE_KNOWLEDGE, caller.subject(), caller.agentId(),
                proposed.getEntry().getPublicId(), proposed.getVersion(),
                CorrelationId.current(), clock.instant(), session, payload));

        // The dock. A cited request moves to PROPOSED, so the question and the
        // answer are joined on the record rather than only in the prose of a
        // claim nobody parses.
        String answered = null;
        if (answersRequest != null && !answersRequest.isBlank()) {
            var dock = acquisitions.getIfAvailable();
            if (dock != null) {
                dock.answered(answersRequest.trim(), proposed.getEntry().getPublicId(),
                        onAuthorityOf, caller);
                answered = dock.whatBecameOf(answersRequest.trim(), proposed.getEntry().getPublicId());
            }
        }

        return new ProposeResult(proposed.getEntry().getPublicId(), proposed.getVersion(),
                proposed.getState().name(), false, CorrelationId.current(), answered);
    }

    /**
     * {@code edrak.record_capability_answer}: an authorised capability's answer,
     * kept as evidence with the identity of the thing that gave it.
     *
     * <p>The owner's rule of 4 October 2026: inside the enterprise an authority
     * may be a person or a capability. A person's answer becomes evidence when
     * their conversation is sealed; a capability's had nowhere to go at all, so
     * a carrier could call an AML service and then had only its own paraphrase
     * to offer. This records the answer itself, and binds any quote of it the
     * carrier has already made.
     *
     * <p>Call it before citing the capability, not after: quotes resolve
     * against words EdrakQi holds, and until the answer is here there are none.
     */
    @Transactional
    public CapabilityAnswerService.Recorded recordCapabilityAnswer(
            String capabilityRegistryId, String endpointName, String tool, String asked,
            String answer, Classification classification, CallerIdentity caller) {
        requireProposeScope(caller);
        var service = capabilityAnswers.getIfAvailable();
        if (service == null) {
            throw new IllegalStateException("This deployment cannot record capability answers.");
        }
        return service.record(capabilityRegistryId, endpointName, tool, asked, answer,
                classification, caller);
    }

    /**
     * {@code edrak.propose_persona}: define who an experience serves.
     *
     * <p>This tool exists because its absence stopped the factory. Confirming an
     * experience requires at least one persona code resolving to a
     * <strong>confirmed</strong> persona version
     * ({@code ExperienceLifecycleService.requireResolvablePersonas}), and until
     * now nothing an agent or a conversation could reach created one: personas
     * were REST-only, and the dev seed that holds them is refused under every
     * production profile. So an agent reading EdrakQi's own instruction —
     * "name the personas; an experience serving nobody cannot be confirmed" —
     * had two moves, and both ended badly. Name nothing, and the proposal is
     * accepted into a state it can never leave: 29 of 31 experience versions on
     * staging have an empty persona list. Name a code nobody has defined, and
     * the proposal is refused outright: five experiences were destroyed at the
     * door that way between 18 September and 2 October, naming
     * {@code patient}, {@code doctor}, {@code customer}, {@code supplier} and
     * {@code small-shop-owner}. The gate punished the agent that complied and
     * admitted the one that did not.
     *
     * <p>It proposes only. A persona becomes usable when a human with authority
     * over its domain confirms it — the same rule as everything else here, and
     * the reason this is not a way around the signature.
     *
     * <p>Idempotent on {@code requestId}, like every other proposal: a retried
     * call returns the first attempt's persona rather than queueing the same
     * audience twice for a person to notice and reject.
     */
    @Transactional
    public ProposeResult proposePersona(String requestId, String code, String name,
                                        com.isc.edrak.persona.ActorType actorType,
                                        String description, List<String> goals,
                                        List<String> constraints, List<String> preferredLanguages,
                                        List<String> domains, Classification classification,
                                        CallerIdentity caller) {
        requireProposeScope(caller);
        var session = com.isc.edrak.session.OriginSession.current();
        var payload = ToolReplay.hash(TOOL_PROPOSE_PERSONA, code, name, actorType, description, goals,
                constraints, preferredLanguages, domains, classification);
        var existing = ToolReplay.sameCall(invocationRepository.findByCallerSubjectAndToolNameAndRequestId(
                caller.subject(), TOOL_PROPOSE_PERSONA, requestId), requestId, session, payload);
        if (existing.isPresent()) {
            var replayed = existing.get();
            return new ProposeResult(replayed.getResultPublicId(), replayed.getResultVersion(),
                    com.isc.edrak.governance.LifecycleState.PROPOSED.name(), true,
                    CorrelationId.current());
        }
        var proposed = personaService.propose(new com.isc.edrak.persona.ProposePersonaCommand(
                code, name, actorType, description,
                goals == null ? List.of() : goals,
                constraints == null ? List.of() : constraints,
                preferredLanguages == null ? List.of() : preferredLanguages,
                domains == null ? List.of() : domains,
                classification == null ? Classification.INTERNAL : classification,
                caller.function(), null), caller);

        invocationRepository.save(new ToolInvocation(
                requestId, TOOL_PROPOSE_PERSONA, caller.subject(), caller.agentId(),
                proposed.getPersona().getPublicId(), proposed.getVersion(),
                CorrelationId.current(), clock.instant(), session, payload));

        return new ProposeResult(proposed.getPersona().getPublicId(), proposed.getVersion(),
                proposed.getState().name(), false, CorrelationId.current());
    }

    /**
     * What {@code edrak.confirm_persona} answers: the persona version, now CONFIRMED, whose suggestion it was, and what
     * the confirmation is recorded as ({@code decidedAs} AGENT_ON_HELIX_SUGGESTION). {@code replayed} when this agent
     * had already confirmed it.
     */
    public record PersonaConfirmation(String canonicalPublicId, String code, long version, String state,
                                      String enrichmentRef, String decidedAs, boolean replayed,
                                      String correlationId) {
    }

    /**
     * {@code edrak.confirm_persona}: Labeeb or Nawaar confirms a definition Helix suggested, once the person agreed
     * with it (the owner, 9 November 2026; ADR-103 amendment 1a). Every rule is
     * {@link com.isc.edrak.persona.PersonaService#confirmHelixSuggestion}'s. A confirmation is its own idempotency: the
     * same call again, once this agent confirmed it, answers {@code replayed} rather than a refusal.
     */
    @Transactional
    public PersonaConfirmation confirmPersona(String reference, Long version, String reason, CallerIdentity caller) {
        if (reference == null || reference.isBlank() || version == null) {
            throw new IllegalArgumentException("Name the persona (PSN-…) and the version Helix suggested.");
        }
        var history = personaService.history(reference.strip());
        var named = history.stream().filter(v -> v.getVersion() == version).findFirst().orElse(null);
        if (named != null && named.getState() == com.isc.edrak.governance.LifecycleState.CONFIRMED
                && caller.subject().equals(named.getValidatedBy())) {
            return confirmation(named, true);
        }
        return confirmation(personaService.confirmHelixSuggestion(reference.strip(), version, reason, caller), false);
    }

    private static PersonaConfirmation confirmation(com.isc.edrak.persona.PersonaVersion v, boolean replayed) {
        return new PersonaConfirmation(v.getPersona().getPublicId(), v.getPersona().getCode(), v.getVersion(),
                v.getState().name(), v.getOriginRef(),
                com.isc.edrak.persona.PersonaService.AGENT_ON_HELIX_SUGGESTION, replayed, CorrelationId.current());
    }

    /**
     * The transport gate admits any caller holding the read scope, because most
     * tools are reads. A write tool checks its own scope here, where the caller
     * is resolved, rather than relying on a URL pattern: every tool arrives at
     * the same endpoint, so there is no path to match on.
     */
    private void requireProposeScope(CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, "TOOL_PROPOSE_KNOWLEDGE", OBJECT_TOOL,
                    null, null, null,
                    Map.of("tool", TOOL_PROPOSE_KNOWLEDGE,
                            "reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new com.isc.edrak.governance.NotAuthorizedException(
                    "Tool %s requires the %s scope."
                            .formatted(TOOL_PROPOSE_KNOWLEDGE, CallerIdentity.SCOPE_PROPOSE));
        }
    }

    private String primaryDomain(List<String> domains) {
        return domains == null || domains.isEmpty() ? null : domains.getFirst();
    }

    /**
     * Recall as a tool sees it: the section 11.2 response, the section 15.1
     * envelope, and the correlation identifier section 16.2 requires.
     */
    public record RecallToolResult(RecallResponse recall, ContextEnvelope contextEnvelope,
                                   String correlationId) {
    }

    /**
     * @param contentIntact   whether the stored content still matches its hash
     * @param objectType      KNOWLEDGE, EXPERIENCE, DECISION, LEARNING, PATTERN,
     *                        ASSEMBLY, PRINCIPLE or PERSONA
     * @param origin          the event that created this version and who caused it
     * @param evidence        what the version rests on, one span per citation
     * @param evidenceSummary {@code "no provenance evidence"} when the list is
     *                        empty; null otherwise
     * @param references      the governed objects the version refers to
     */
    public record ProvenanceTrace(
            String objectType,
            String canonicalId,
            String canonicalPublicId,
            Long version,
            String state,
            Integer authorityLevel,
            String ownerFunction,
            String contentHash,
            boolean contentIntact,
            String effectiveFrom,
            String effectiveTo,
            Origin origin,
            List<ValidationStep> validationChain,
            List<EvidenceSpan> evidence,
            String evidenceSummary,
            List<ObjectReference> references,
            String correlationId) {
    }

    /**
     * How a version came to exist: the audited creation event. The actor is
     * the principal the audit plane holds; the function is what the object
     * carries as its owner.
     */
    public record Origin(String action, String actor, String actorType, String agentId,
                         String function, String occurredAt, String correlationId) {
    }

    public record ValidationStep(String decision, String decidedBy, String decidedByFunction,
                                 Integer authorityLevel, String decidedAt, String reason) {
    }

    /**
     * One piece of evidence. A document span carries the artifact and locator;
     * a conversation statement carries, in addition, the session, the
     * statement's sequence, the speaker's function and when it was said. The
     * speaker's accountable principal is present only for a validator cleared
     * to RESTRICTED (ADR-036, amendment 3). A citation made by quote before the
     * session was sealed carries the quote; {@code resolved} says whether a
     * statement of the sealed transcript was found to contain it.
     */
    /**
     * @param withheld why the evidence beneath this object is named but not
     *                 shown. Null when the reader is cleared for the source
     *                 artifact as well as for the object distilled from it.
     *                 Architecture, 1 October: provenance linkage survives
     *                 distillation and visibility follows each linked
     *                 object's own authorization — access to a distillate
     *                 never implies access to its source evidence.
     * @param testimony for a conversation statement, how its words came to be
     *                 on the record: {@code FIRST_HAND} (the person typed them
     *                 while signed in), {@code RELAYED} (an agent says the
     *                 person said them) or {@code NOT_STATED}. A citation
     *                 resting on relayed words rests on that agent's account,
     *                 and the reader is entitled to know it.
     * @param relayedBy the agent that relayed the statement, when one did
     */
    public record EvidenceSpan(String artifactPublicId, String artifactSha256, String objectUri,
                               String locatorType, String locator, String excerpt,
                               String extractionMethod, String extractionVersion,
                               String sourceKind, String sessionId, Integer sequence,
                               String speakerFunction, String speakerPrincipalRef,
                               String spokenAt, String protocolVersion,
                               String quote, String assertion, boolean resolved,
                               String unresolvedReason, String withheld,
                               String testimony, String relayedBy) {

        /** The shape before a statement said who put it on the record. */
        public EvidenceSpan(String artifactPublicId, String artifactSha256, String objectUri,
                            String locatorType, String locator, String excerpt,
                            String extractionMethod, String extractionVersion,
                            String sourceKind, String sessionId, Integer sequence,
                            String speakerFunction, String speakerPrincipalRef,
                            String spokenAt, String protocolVersion,
                            String quote, String assertion, boolean resolved,
                            String unresolvedReason, String withheld) {
            this(artifactPublicId, artifactSha256, objectUri, locatorType, locator, excerpt,
                    extractionMethod, extractionVersion, sourceKind, sessionId, sequence,
                    speakerFunction, speakerPrincipalRef, spokenAt, protocolVersion,
                    quote, assertion, resolved, unresolvedReason, withheld, null, null);
        }

        /** The shape every caller used before evidence could be named without being shown. */
        public EvidenceSpan(String artifactPublicId, String artifactSha256, String objectUri,
                            String locatorType, String locator, String excerpt,
                            String extractionMethod, String extractionVersion,
                            String sourceKind, String sessionId, Integer sequence,
                            String speakerFunction, String speakerPrincipalRef,
                            String spokenAt, String protocolVersion,
                            String quote, String assertion, boolean resolved, String unresolvedReason) {
            this(artifactPublicId, artifactSha256, objectUri, locatorType, locator, excerpt,
                    extractionMethod, extractionVersion, sourceKind, sessionId, sequence,
                    speakerFunction, speakerPrincipalRef, spokenAt, protocolVersion,
                    quote, assertion, resolved, unresolvedReason, null);
        }
    }

    /** A governed object this version refers to, by public id or code. */
    public record ObjectReference(String type, String reference, Long version) {
    }

    /**
     * @param replayed true when a previous call with this request id produced
     *                 this result, so the caller can tell a retry from a create
     */
    /**
     * @param answered what became of the acquisition request the proposal
     *                 cited, in a sentence — joined, already answered by
     *                 another claim, or naming nothing live — or null when it
     *                 cited none (ADR-065). The carrier is told which
     *                 experience its answer now serves, so a mismatch is
     *                 visible to it rather than only to a later reader.
     */
    /**
     * @param capabilityWarnings ADR-086, on {@code edrak.propose_experience}: each capability reference the register
     *                           does not hold, or holds without a person behind it, and how to fix it (a register
     *                           id, or the declared gap {@code gap.<short-name>}). Confirming refuses an unresolved
     *                           one ({@code CAPABILITY_REF_UNRESOLVED}). Left out when there is none.
     */
    public record ProposeResult(String canonicalPublicId, Long version, String state,
                                boolean replayed, String correlationId, String answered,
                                @com.fasterxml.jackson.annotation.JsonInclude(
                                        com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                                List<String> capabilityWarnings) {
        public ProposeResult(String canonicalPublicId, Long version, String state,
                             boolean replayed, String correlationId, String answered) {
            this(canonicalPublicId, version, state, replayed, correlationId, answered, null);
        }

        public ProposeResult(String canonicalPublicId, Long version, String state,
                             boolean replayed, String correlationId) {
            this(canonicalPublicId, version, state, replayed, correlationId, null, null);
        }
    }

    /**
     * {@code edrak.find_similar_experiences}: what has this enterprise already
     * built that is shaped like what I am about to build?
     *
     * <p>Section 13's "Assemble Before Build" depends on this being callable
     * and answerable. An agent that cannot find the precedent will design past
     * it, and the enterprise will pay twice for the same experience.
     */
    @Transactional(readOnly = true)
    public SimilarExperienceResult findSimilarExperiences(String question, String referenceCode,
                                                          List<String> capabilities,
                                                          List<String> domains, Integer limit,
                                                          CallerIdentity caller) {
        return findSimilarExperiences(question, referenceCode, capabilities, domains, limit,
                false, caller);
    }

    /** The same search, reaching working memory as well when asked (ADR-033). */
    @Transactional(readOnly = true)
    public SimilarExperienceResult findSimilarExperiences(String question, String referenceCode,
                                                          List<String> capabilities,
                                                          List<String> domains, Integer limit,
                                                          boolean includeProposed,
                                                          CallerIdentity caller) {
        var query = new SimilarExperienceQuery(question, referenceCode, capabilities,
                List.of(), List.of(), domains == null ? List.of() : domains,
                limit == null ? 0 : limit, includeProposed);
        var matches = experienceRecallService.findSimilar(query, caller);
        return new SimilarExperienceResult(matches,
                includeProposed ? List.of() : alreadyBegun(query, matches, caller),
                CorrelationId.current());
    }

    /**
     * {@code edrak.get_experience}: one experience, with the context that makes
     * it reusable — the patterns it instantiates, the decisions behind it and
     * the principles it answers to.
     */
    @Transactional(readOnly = true)
    public ExperienceDetail getExperience(String reference, CallerIdentity caller) {
        return getExperience(reference, false, List.of(), caller);
    }

    /**
     * One experience, optionally including one that is still proposed.
     *
     * <p>The default is unchanged and stays that way: an experience states how
     * a person will be treated, and until an authority has confirmed it, that is
     * a draft. What changes is that a draft is no longer unreachable — an agent
     * continuing work someone else began could previously establish only that
     * something existed, never what it said, which is not continuity.
     */
    @Transactional(readOnly = true)
    public ExperienceDetail getExperience(String reference, boolean includeProposed,
                                          List<String> include, CallerIdentity caller) {
        // The clearance gate and the read audit live with the experience, so
        // every route to it is gated the same way.
        var summary = experienceRecallService.visible(reference, includeProposed, caller);
        // Compact by default. An experience is a governed cognitive object with
        // a retrievable history, but "what does this experience say" and "what
        // has happened to it" are different questions asked at different
        // moments, and answering both every time makes the common one expensive.
        var wanted = expansions(include);
        // Working memory (ADR-033): a caller continuing a proposal may read the
        // proposed decisions and learnings filed against it, through the
        // experience rather than by searching for them. Each says PROPOSED.
        var workingMemory = includeProposed && caller.mayReadProposals();
        return new ExperienceDetail(
                summary,
                contextAssembler.patternsFor(List.of(summary)),
                contextAssembler.decisionsFor(List.of(summary), workingMemory, caller),
                contextAssembler.principlesFor(List.of(summary)),
                wanted.contains(HistoryElement.LEARNINGS)
                        ? contextAssembler.learningsFor(List.of(summary), workingMemory, caller) : null,
                wanted.isEmpty() ? null : historyOf(summary, wanted, caller),
                standingOf(reference),
                CorrelationId.current());
    }

    /**
     * Which history elements the caller asked for.
     *
     * <p>{@code ALL} is the whole of it, which is what a bare "include the
     * history" means. An unrecognised name is refused rather than ignored: a
     * caller who asked for CRITIQES and silently received nothing would conclude
     * there were none.
     */
    /**
     * How this experience stands to the rest of the portfolio, or nothing when
     * it has no confirmed flow yet — which is the normal early state and not a
     * failure worth refusing a read over.
     */
    private Standing standingOf(String reference) {
        var reading = composition.getIfAvailable();
        if (reading == null) {
            return Standing.NONE;
        }
        var composed = reading.readingIfAssembled(reference);
        if (composed.isEmpty()) {
            return Standing.NONE;
        }
        try {
            var dependsOn = composed.get().requires().stream()
                    .filter(required -> !required.producedBy().isEmpty())
                    .map(required -> {
                        var first = required.producedBy().getFirst();
                        return new Standing.Depends(required.wordAsWritten(), first.experienceCode(),
                                first.experiencePublicId(), first.stepKey());
                    })
                    .toList();
            var ingredientOf = reading.dependentsOf(reference).stream()
                    .map(dependent -> new Standing.Feeds(dependent.experienceCode(), dependent.experiencePublicId(),
                            dependent.wordAsWritten(), dependent.declaredAsPrecondition()))
                    .toList();
            return new Standing(dependsOn, ingredientOf);
        } catch (RuntimeException noFlowYet) {
            return Standing.NONE;
        }
    }

    private java.util.EnumSet<HistoryElement> expansions(List<String> include) {
        if (include == null || include.isEmpty()) {
            return java.util.EnumSet.noneOf(HistoryElement.class);
        }
        var wanted = java.util.EnumSet.noneOf(HistoryElement.class);
        for (var name : include) {
            var normalised = name == null ? "" : name.trim().toUpperCase(java.util.Locale.ROOT);
            if (normalised.equals("ALL")) {
                return java.util.EnumSet.allOf(HistoryElement.class);
            }
            try {
                wanted.add(HistoryElement.valueOf(normalised));
            } catch (IllegalArgumentException unknown) {
                throw new IllegalArgumentException(
                        ("'%s' is not a history element. Ask for any of %s, or ALL.")
                                .formatted(name, java.util.Arrays.toString(
                                        HistoryElement.values())));
            }
        }
        return wanted;
    }

    /** The retrievable history of an experience, one element at a time. */
    public enum HistoryElement {
        /** Constitutional critiques taken on it, and what each found. */
        CRITIQUES,
        /** Confirm and reject decisions taken on its versions, and by whom. */
        VALIDATIONS,
        /** What running it has shown, counted. */
        EPISODES,
        /** What the enterprise concluded from those runs. */
        LEARNINGS,
        /** Why it is composed as it is. Also returned by default. */
        DECISIONS
    }

    /**
     * The critiques taken on an experience and what running it has shown.
     *
     * <p>Read through the same clearance gate as everything else: an episode
     * carries a classification and a caller who may not read it does not see it
     * counted either, because a count is an answer about the objects behind it.
     */
    private ExperienceHistory historyOf(ExperienceRecallService.SimilarExperience summary,
                                        java.util.Set<HistoryElement> wanted,
                                        CallerIdentity caller) {
        var experienceId = java.util.UUID.fromString(summary.canonicalObjectId());

        // A critique describes the version it judged, so it is shown only where
        // that version would be.
        var seen = !wanted.contains(HistoryElement.CRITIQUES) ? java.util.Set.<Long>of()
                : critic.versionsVisibleTo(experienceId, caller);
        var critiques = !wanted.contains(HistoryElement.CRITIQUES) ? null : critiqueRepository
                .findByExperienceIdOrderByCreatedAtDesc(experienceId).stream()
                .filter(critique -> seen.contains(critique.getExperienceVersion()))
                .map(critique -> new CritiqueSummary(
                        critique.getPublicId(),
                        critique.getExperienceVersion(),
                        critique.getViolationCount(),
                        critique.getAdvisoryCount(),
                        critique.getPrinciplesChecked(),
                        critique.getPrinciplesDeferred(),
                        critique.getRequestedBy(),
                        critique.getCreatedAt() == null ? null : critique.getCreatedAt().toString()))
                .toList();

        // Against the version id, not the aggregate id. Confirmation records a
        // decision about a specific version — which is the only thing a
        // decision about an experience can be about — and querying the
        // aggregate returned nothing for experiences that genuinely had one.
        var versionId = experienceRecallService.versionIdOf(
                summary.canonicalPublicId(), summary.version());
        var validations = !wanted.contains(HistoryElement.VALIDATIONS) ? null
                : validationRepository
                        .findByCanonicalObjectIdAndObjectTypeOrderByDecidedAtAsc(
                                versionId, AuditService.OBJECT_EXPERIENCE_VERSION).stream()
                        .map(record -> new ValidationStep(
                                record.getDecision().name(),
                                record.getDecidedBy(),
                                record.getDecidedByFunction(),
                                record.getDecidedAuthority(),
                                record.getDecidedAt() == null ? null
                                        : record.getDecidedAt().toString(),
                                record.getReason()))
                        .toList();

        if (!wanted.contains(HistoryElement.EPISODES)) {
            return new ExperienceHistory(critiques, validations, null);
        }

        var episodes = episodeRepository
                .findByExperienceIdOrderByStartedAtDesc(experienceId).stream()
                .filter(episode -> caller.mayRead(episode.getClassification()))
                .toList();

        var digest = new EpisodeDigest(
                episodes.size(),
                tally(episodes.stream().map(episode -> episode.getStatus().name())),
                // Only runs that stopped somewhere have a terminal step, and
                // those are the ones worth counting.
                tally(episodes.stream()
                        .map(com.isc.edrak.episode.Episode::getTerminalStep)
                        .filter(step -> step != null && !step.isBlank())),
                tally(episodes.stream()
                        .map(episode -> episode.getEnvironment() == null
                                ? "unstated" : episode.getEnvironment())),
                episodes.isEmpty() || episodes.get(0).getStartedAt() == null
                        ? null : episodes.get(0).getStartedAt().toString());

        return new ExperienceHistory(critiques, validations, digest);
    }

    private Map<String, Long> tally(java.util.stream.Stream<String> values) {
        return values.collect(java.util.stream.Collectors.groupingBy(
                value -> value, java.util.TreeMap::new, java.util.stream.Collectors.counting()));
    }

    /**
     * {@code edrak.get_definitions}: the governed identifiers a write may use.
     *
     * <p>Several write tools require codes the enterprise controls and refuse
     * the whole call when one names nothing — {@code personaCodes} on
     * propose_experience, {@code metricCodes} on record_episode. An agent had
     * no way to find out what those codes are. It could only guess, write, and
     * discover the answer from a rejection, or worse from a reviewer weeks
     * later; the FMCG validation proposed an experience against two persona
     * codes that no confirmed persona defines, and nothing told it so.
     *
     * <p>The rule this closes is general: if a write requires an
     * enterprise-controlled identifier, there must be a supported way to
     * discover or validate it before writing. One tool rather than one per
     * registry, because the agent's question is one question — what may I name
     * here? — and because the answer for a new registry should be a new kind
     * rather than a new tool.
     *
     * <p>Confirmed definitions only. A proposed persona is not one the
     * enterprise has agreed to serve, and offering it here would invite an
     * experience built on it.
     */
    @Transactional(readOnly = true)
    public DefinitionsResult getDefinitions(String kind, CallerIdentity caller) {
        var requested = kind == null ? "" : kind.trim().toUpperCase(java.util.Locale.ROOT);
        var definitions = switch (requested) {
            case "PERSONA" -> personaService.confirmedPersonas().stream()
                    .filter(version -> caller.mayRead(version.getClassification()))
                    .map(version -> new GovernedDefinition(
                            "PERSONA",
                            version.getPersona().getCode(),
                            version.getPersona().getPublicId(),
                            version.getName(),
                            version.getDescription(),
                            version.getDomainCodes(),
                            version.getVersion(),
                            version.getState().name(),
                            version.getAuthorityLevel(),
                            Map.of("actorType", String.valueOf(version.getActorType()),
                                    "goals", String.join("; ", version.getGoals()),
                                    "constraints", String.join("; ", version.getConstraints()))))
                    .toList();
            case "METRIC", "OUTCOME" -> outcomeService.confirmedOutcomes().stream()
                    .filter(version -> caller.mayRead(version.getClassification()))
                    .map(version -> new GovernedDefinition(
                            "METRIC",
                            version.getOutcome().getCode(),
                            version.getOutcome().getPublicId(),
                            version.getName(),
                            version.getDescription(),
                            version.getDomainCodes(),
                            version.getVersion(),
                            version.getState().name(),
                            version.getAuthorityLevel(),
                            Map.of("unit", String.valueOf(version.getUnit()),
                                    "direction", String.valueOf(version.getDirection()),
                                    "target", String.valueOf(version.getTargetValue()))))
                    .toList();
            case "DOMAIN" -> domainRegistry.confirmedDomains().stream()
                    .filter(version -> caller.mayRead(version.getClassification()))
                    .map(version -> new GovernedDefinition(
                            "DOMAIN",
                            version.getDomain().getCode(),
                            version.getDomain().getPublicId(),
                            version.getName(),
                            version.getDescription(),
                            List.of(),
                            version.getVersion(),
                            version.getState().name(),
                            version.getAuthorityLevel(),
                            Map.of("confirmationAuthorities",
                                    String.join(", ", version.getConfirmationAuthorities()),
                                    "aliases", String.join(", ", version.getAliases()),
                                    "effectiveFrom", String.valueOf(version.getEffectiveFrom()),
                                    // ADR-029: an agent asking a business
                                    // question should be able to see which
                                    // domains its question will not reach.
                                    "kind", version.getKind().name())))
                    .toList();
            // What the enterprise can actually do, as EdrakQi's register holds
            // it. There was no way to ask this: a capability could be read one
            // at a time by name, or the enterprise could be asked which one
            // performs a named action — so "what can ISC do?" had no answer
            // path at all, and a person who asked got nothing (29 September).
            case "CAPABILITY" -> capabilityRepository.findAll().stream()
                    .filter(c -> caller.mayRead(c.getClassification()))
                    .sorted(java.util.Comparator.comparing(com.isc.edrak.capabilitycontext.CapabilityReference::getRegistryId))
                    .map(c -> new GovernedDefinition(
                            "CAPABILITY",
                            c.getRegistryId(),
                            c.getPublicId(),
                            c.getName(),
                            c.getDescription(),
                            List.of(),
                            0L,
                            "REGISTERED",
                            0,
                            Map.of("provider", provider(c.getRegistryId()),
                                    // Said out loud, because both were being read as
                                    // enterprise capability and neither is: a sandbox
                                    // tool changes nothing real, and a twin is the same
                                    // tool filed under a second provider name.
                                    "sandbox", String.valueOf(c.getRegistryId().contains("sandbox")),
                                    "source", String.valueOf(c.getRegistrySource()),
                                    "ownerFunction", String.valueOf(c.getOwnerFunction()))))
                    .toList();
            default -> throw new IllegalArgumentException(
                    ("No definition registry named '%s'. Governed identifier kinds are "
                            + "PERSONA, METRIC, DOMAIN and CAPABILITY. Constitution principles "
                            + "come from get_constitution, patterns from get_pattern, and one "
                            + "capability in depth from get_capability_context.").formatted(kind));
        };
        var normalised = requested.equals("OUTCOME") ? "METRIC" : requested;
        var proposed = switch (normalised) {
            case "DOMAIN" -> domainRegistry.proposedDomainCodes().size();
            case "PERSONA" -> personaService.proposedCount();
            case "METRIC" -> outcomeService.proposedCount();
            default -> 0;
        };
        String note = null;
        if (definitions.isEmpty()) {
            note = switch (normalised) {
                case "DOMAIN" -> proposed == 0
                        ? "No area of ISC's work is recognised yet. Areas are recognised by the Knowledge Office on the EdrakQi console; nothing can be filed until one is."
                        : proposed + " area(s) are proposed and await the Knowledge Office's confirmation on the EdrakQi console; until then nothing can be filed under them.";
                // It used to say "proposed on the console", and the console has no
                // such act — so the one instruction that could unblock a
                // confirmation sent the reader to a page that does not exist.
                // Name the tool that actually does it.
                case "PERSONA" -> proposed == 0
                        ? "No persona is confirmed yet. An experience may be proposed without one, and then it can never be confirmed \u2014 so define the audience first with "
                                + TOOL_PROPOSE_PERSONA + ", and its domain's authority confirms it."
                        : proposed + " persona(s) are proposed and await confirmation by their domain's authority; "
                                + "propose another with " + TOOL_PROPOSE_PERSONA + " if the audience you need is not among them.";
                default -> proposed == 0
                        ? "No metric is confirmed yet; recording an episode needs one, proposed on the console and confirmed by its domain's authority."
                        : proposed + " metric(s) are proposed and await confirmation.";
            };
        }
        return new DefinitionsResult(normalised, definitions, proposed, note, CorrelationId.current());
    }

    /**
     * One governed identifier an agent may name in a write.
     *
     * @param attributes what this kind carries that the others do not — a
     *                   persona's actor type and goals, a metric's unit,
     *                   direction and target. Kept as a map so a new registry
     *                   does not need a new response shape
     */
    public record GovernedDefinition(String kind, String code, String canonicalPublicId,
                                     String name, String description, List<String> domainCodes,
                                     long version, String state, int authorityLevel,
                                     Map<String, String> attributes) {
    }

    /** What may be named, for one kind. */
    /**
     * @param proposed how many of this kind exist only as proposals; with an empty
     *                 {@code definitions} this is what tells "not seeded" from "seeded, no match"
     * @param note     what the emptiness means and who ends it, in words
     */
    public record DefinitionsResult(String kind, List<GovernedDefinition> definitions,
                                    int proposed, String note, String correlationId) {
    }

    /** The system a capability belongs to, from the prefix its registry id carries. */
    private static String provider(String registryId) {
        var at = registryId == null ? -1 : registryId.indexOf('.');
        return at <= 0 ? "unknown" : registryId.substring(0, at);
    }

    /** {@code edrak.get_pattern}: one reusable pattern, as confirmed. */
    @Transactional(readOnly = true)
    public PatternDetail getPattern(String reference, CallerIdentity caller) {
        var version = patternService.requireConfirmed(reference);
        if (!caller.mayRead(version.getClassification())) {
            auditService.recordDenied(caller, "TOOL_GET_PATTERN", OBJECT_TOOL,
                    version.getPattern().getId(), version.getPattern().getPublicId(),
                    version.getVersion(), Map.of("tool", TOOL_GET_PATTERN));
            throw new NotAuthorizedException("Caller is not cleared to read this pattern.");
        }
        auditService.recordRead(caller, "TOOL_GET_PATTERN", OBJECT_TOOL,
                version.getPattern().getId(), version.getPattern().getPublicId(),
                version.getVersion(), Map.of("tool", TOOL_GET_PATTERN));
        return new PatternDetail(
                version.getPattern().getPublicId(),
                version.getPattern().getCode(),
                version.getVersion(),
                version.getName(),
                version.getSummary(),
                version.getApplicability(),
                version.getCapabilityRefs(),
                version.getPrincipleCodes(),
                version.getDomainCodes(),
                version.getClassification().name(),
                version.getAuthorityLevel(),
                CorrelationId.current());
    }

    /**
     * {@code edrak.get_constitution}: the principles an agent is bound by
     * (section 13).
     *
     * <p>Returned with each principle's interpretation and normative test, not
     * just its name. An agent told to honour "Identity First" without being
     * told what that requires of it will honour its own guess.
     */
    @Transactional(readOnly = true)
    public ConstitutionResult getConstitution(List<String> codes, CallerIdentity caller) {
        return getConstitution(codes, null, caller);
    }

    /**
     * The same, and the half that was missing: fetch by <em>meaning</em> rather
     * than by code.
     *
     * <p>On 26 September the conversation's prompt stopped carrying every
     * principle with its normative test — roughly 600 tokens on a model that
     * caches nothing — and started carrying the index instead: the nineteen
     * codes and their names, about 200 tokens, on the reasoning that "what any
     * one of them demands is worth fetching for the one that bears on the
     * matter". The same change built {@code ConstitutionRecallService} so it
     * could be fetched by meaning, and projected the principles into the
     * semantic index so there was something to search.
     *
     * <p>Nothing connected the two. This tool took codes only, so a designer
     * could fetch a principle only by guessing which of nineteen names covered
     * the matter in hand, and {@code bearingOn} had no caller anywhere outside
     * its own tests — verified on 3 October, when the index it searches was
     * also found to have been empty since the day the Constitution was
     * confirmed. The capability, the corpus and the prompt were each built and
     * never joined.
     *
     * <p>So: {@code about} asks the question the index exists to answer. Codes
     * still win when both are given — an explicit request is never second-guessed
     * — and an {@code about} the index cannot answer returns nothing rather than
     * the whole Constitution, because a designer who asked which principles bear
     * on a matter is better served by silence than by nineteen.
     */
    public ConstitutionResult getConstitution(List<String> codes, String about,
                                              CallerIdentity caller) {
        var byMeaning = (codes == null || codes.isEmpty())
                && about != null && !about.isBlank();
        var selected = codes;
        if (byMeaning) {
            selected = constitutionRecall.bearingOn(about, BEARING_MOST, caller).stream()
                    .map(com.isc.edrak.constitution.ConstitutionRecallService.Bearing::code)
                    .toList();
            if (selected.isEmpty()) {
                auditService.recordRead(caller, "TOOL_GET_CONSTITUTION", OBJECT_TOOL,
                        null, null, null,
                        Map.of("tool", TOOL_GET_CONSTITUTION, "about", true, "principles", 0));
                return new ConstitutionResult(List.of(), CorrelationId.current());
            }
        }
        var principles = selected == null || selected.isEmpty()
                ? constitutionService.confirmedPrinciples()
                : constitutionService.confirmedPrinciples(selected);
        var result = principles.stream()
                .filter(version -> caller.mayRead(version.getClassification()))
                .map(version -> new RecallResponse.RecalledPrinciple(
                        version.getPrinciple().getPublicId(),
                        version.getPrinciple().getCode(),
                        version.getVersion(),
                        version.getTitle(),
                        version.getInterpretation(),
                        version.getNormativeTest(),
                        version.getAntiPatterns(),
                        version.getAuthorityLevel()))
                .toList();
        auditService.recordRead(caller, "TOOL_GET_CONSTITUTION", OBJECT_TOOL, null, null, null,
                Map.of("tool", TOOL_GET_CONSTITUTION, "principles", result.size()));
        return new ConstitutionResult(result, CorrelationId.current());
    }

    public record SimilarExperienceResult(
            List<ExperienceRecallService.SimilarExperience> experiences,
            List<AlreadyBegun> alreadyBegun, String correlationId) {
    }

    /**
     * Work that exists but is not the enterprise's intention yet.
     *
     * <p>Every experience ISC holds today is proposed — confirming one is a
     * person's act and nobody has performed it. A recall that answers from
     * confirmed knowledge alone therefore answers <em>nothing</em> to every
     * question, and an agent cannot tell "ISC has never looked at this" from
     * "ISC has ten versions of this". On 28 September Labeeb built a second
     * coffee-discovery application beside EXP-00000009, because EdrakQi's
     * silence read as absence.
     *
     * <p>So a proposal is never returned as an answer — it stays out of
     * {@code experiences}, which means confirmed — and it is never hidden
     * either. This is the naming of it: enough to recognise the work and go
     * and read it, and nothing that could be mistaken for settled. The
     * definition still needs {@code includeProposed}.
     */
    public record AlreadyBegun(String canonicalPublicId, String code, String name, String state,
                               long version, String note) {

        static AlreadyBegun of(ExperienceRecallService.SimilarExperience found) {
            return new AlreadyBegun(found.canonicalPublicId(), found.code(), found.name(),
                    "PROPOSED", found.version(),
                    "Work on this already exists and nobody has confirmed it. Continue it — "
                            + "read it with get_experience(includeProposed: true) and propose the "
                            + "next version — rather than beginning again. It is not ISC's "
                            + "settled intention and must not be cited as such.");
        }
    }

    /**
     * What already exists for this question and is not confirmed, minus
     * whatever the confirmed answer already carried.
     *
     * <p>Only for a caller who may read proposals: to anyone else the
     * existence of a draft is not theirs to know.
     */
    private List<AlreadyBegun> alreadyBegun(SimilarExperienceQuery query,
                                            List<ExperienceRecallService.SimilarExperience> confirmed,
                                            CallerIdentity caller) {
        if (!caller.mayReadProposals()) {
            return List.of();
        }
        var answered = confirmed.stream()
                .map(ExperienceRecallService.SimilarExperience::canonicalPublicId)
                .collect(java.util.stream.Collectors.toSet());
        try {
            return experienceRecallService.findSimilar(query.includingProposed(), caller).stream()
                    .filter(found -> !answered.contains(found.canonicalPublicId()))
                    .map(AlreadyBegun::of)
                    .toList();
        } catch (RuntimeException unreadable) {
            // Naming what exists is an improvement on the answer, never a
            // reason to fail it.
            LoggerFactory.getLogger(McpToolService.class)
                    .warn("Could not look for work already begun: {}", unreadable.getMessage());
            return List.of();
        }
    }

    public record ExperienceDetail(
            ExperienceRecallService.SimilarExperience experience,
            List<RecallResponse.RecalledPattern> patterns,
            List<RecallResponse.RecalledDecision> decisions,
            List<RecallResponse.RecalledPrinciple> constitution,
            List<RecallResponse.RecalledLearning> learnings,
            ExperienceHistory history,
            Standing standing,
            String correlationId) {
    }

    /** A proposed flow, what the validator made of it, and what the Constitution says. */
    /**
     * @param patternCoverage ADR-087: when the journey names a transaction pattern, its flows and the step that
     *                        carries each — {@code {transactionPattern, version, state, flows, covered, uncovered}};
     *                        null otherwise
     */
    public record AssemblyProposal(String assembly, long version, String state, boolean valid,
                                   Map<String, Object> validation, List<ConstitutionalNote> constitution,
                                   String next, String correlationId, String compositionDecision,
                                   Map<String, Object> patternCoverage) {

        public AssemblyProposal(String assembly, long version, String state, boolean valid,
                                Map<String, Object> validation, List<ConstitutionalNote> constitution,
                                String next, String correlationId, String compositionDecision) {
            this(assembly, version, state, valid, validation, constitution, next, correlationId, compositionDecision,
                    null);
        }
    }

    /** ADR-087: the linkage rule readiness reads, for a journey following a pattern. Optional on the surface. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.review.ExperienceJourneyService> journeyReview;

    @org.springframework.beans.factory.annotation.Autowired
    void setJourneyReview(
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.review.ExperienceJourneyService> journeyReview) {
        this.journeyReview = journeyReview;
    }

    /** ADR-087: the transaction patterns a journey is derived from or checked against; optional on the surface. */
    private com.isc.edrak.transaction.TransactionPatternRegister transactionPatterns;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTransactionPatterns(com.isc.edrak.transaction.TransactionPatternRegister transactionPatterns) {
        this.transactionPatterns = transactionPatterns;
    }

    /** One thing the Constitution says about a design that is still a proposal. */
    public record ConstitutionalNote(String principle, String severity, String step, String says) {
    }

    /**
     * {@code edrak.propose_assembly}: compose the flow a person will actually
     * meet, and hear the Constitution about it.
     *
     * <p>An agent could propose an experience — what it is for, whom it serves,
     * what it should leave the person with — and then had no way to say how it
     * would go. Composing the flow existed only at the console and over the
     * REST API, so the manufacturing step was closed to the surface EdrakQi is
     * actually used through.
     *
     * <p>Two judgements come back, and they answer different questions. The
     * validator says whether the document holds together: steps in an order,
     * outcomes that meet, no cycles. The Constitution says whether what is
     * described should be built that way at all. Neither blocks: the proposal
     * is recorded either way, PROPOSED, and an authority decides.
     */
    @Transactional
    public AssemblyProposal proposeAssembly(String ealDocument, String classification,
                                            String ownerFunction, CallerIdentity caller) {
        var version = assemblyService.propose(ealDocument,
                classification == null || classification.isBlank()
                        ? com.isc.edrak.common.Classification.INTERNAL
                        : com.isc.edrak.common.Classification.valueOf(classification.strip().toUpperCase(java.util.Locale.ROOT)),
                ownerFunction, null, caller);
        var advice = constitutionalAdvice(version, caller);
        return new AssemblyProposal(version.getAssembly().getPublicId(), version.getVersion(),
                version.getState().name(), version.isValid(),
                version.getValidationReport() == null ? Map.of() : version.getValidationReport(),
                advice,
                version.isValid()
                        ? (advice.isEmpty()
                            ? "Recorded as a proposal. An authority over the experience's area confirms it."
                            : "Recorded as a proposal, and the Constitution has something to say about it (above). "
                              + "Change the design with the person before asking anyone to confirm it.")
                        : "Recorded as a proposal, but the validator found problems (above): say what they are and fix them.",
                CorrelationId.current(), null);
    }

    /**
     * {@code edrak.propose_assembly} with the journey told as steps: EdrakQi
     * writes the EAL from them, against the experience's newest version, and
     * keeps the storyboard beside it, so the blueprint can be finished without
     * anyone writing EAL by hand (ADR-083). A step with no capability is a
     * declared gap. The same road the console chat travels.
     */
    @Transactional
    public AssemblyProposal proposeJourney(String experienceRef, String intent, List<String> principles,
                                           List<String> preconditions, List<com.isc.edrak.assembly.Journey.Step> steps,
                                           List<String> success, String why, String classification,
                                           String ownerFunction, CallerIdentity caller) {
        return proposeJourney(experienceRef, intent, principles, preconditions, steps, success, why, classification,
                ownerFunction, null, caller);
    }

    /**
     * The journey as steps, following a transaction pattern (ADR-087). Named without steps, EdrakQi derives the
     * steps from the pattern's flows: its parties act, its steps (else its exchanges) become steps, each a declared
     * capability gap, since a pattern names no capability. Named with steps, EdrakQi checks every flow is carried by
     * a step and says which are not. Either way the result carries the coverage.
     */
    @Transactional
    public AssemblyProposal proposeJourney(String experienceRef, String intent, List<String> principles,
                                           List<String> preconditions, List<com.isc.edrak.assembly.Journey.Step> steps,
                                           List<String> success, String why, String classification,
                                           String ownerFunction, String transactionPattern, CallerIdentity caller) {
        if (experienceRef == null || experienceRef.isBlank()) {
            throw new IllegalArgumentException("Name the experience the journey belongs to (EXP-… or its code).");
        }
        var experience = experienceLifecycle.require(experienceRef.strip());
        var versions = experienceVersions.findByExperienceIdOrderByVersionAsc(experience.getId());
        if (versions.isEmpty()) {
            throw new IllegalArgumentException("The experience " + experienceRef + " has no version to compose.");
        }
        var newest = versions.get(versions.size() - 1);
        com.isc.edrak.transaction.TransactionPatternVersion pattern = null;
        var flows = List.<com.isc.edrak.assembly.PatternJourney.Flow>of();
        if (transactionPattern != null && !transactionPattern.isBlank()) {
            if (transactionPatterns == null) {
                throw new IllegalStateException("Transaction patterns are not available on this instance.");
            }
            pattern = transactionPatterns.require(transactionPattern.strip(), caller);
            var ref = pattern.getPattern().getPublicId();
            // ADR-087: a journey follows a pattern of its own experience, by the rule readiness reads; and what is
            // drawn from the pattern is at least as sensitive as the pattern.
            var linkage = journeyReview == null ? null : journeyReview.getIfAvailable();
            if (linkage != null && !linkage.patternLinked(experience, newest, ref, caller)) {
                throw new com.isc.edrak.governance.RefusedException("PATTERN_NOT_LINKED", 422, ref + " is not linked "
                        + "to " + experience.getPublicId() + ": the version was not composed from it, it does not name "
                        + "the experience, and no confirmed solution or service of the experience runs through it.",
                        "Name a pattern of this experience (edrak.recall_transaction_patterns), or propose the pattern "
                                + "naming the experience in experienceRefs first.", "transactionPattern");
            }
            var patternLevel = pattern.getClassification();
            if (classification == null || classification.isBlank()) {
                classification = patternLevel.isAtLeastAsSensitiveAs(com.isc.edrak.common.Classification.INTERNAL)
                        ? patternLevel.name() : com.isc.edrak.common.Classification.INTERNAL.name();
            } else if (!com.isc.edrak.common.Classification.valueOf(classification.strip().toUpperCase(java.util.Locale.ROOT))
                    .isAtLeastAsSensitiveAs(patternLevel)) {
                throw new com.isc.edrak.governance.RefusedException("CLASSIFICATION_BELOW_PATTERN", 422, "The journey "
                        + "follows " + ref + ", which is " + patternLevel + "; it cannot be classified "
                        + classification.strip().toUpperCase(java.util.Locale.ROOT) + ".",
                        "Classify it " + patternLevel + " or above, or leave classification out.", "classification");
            }
            flows = com.isc.edrak.assembly.PatternJourney.flows(ref, pattern.getSteps(), pattern.getExchanges());
            if (steps == null || steps.isEmpty()) {
                steps = com.isc.edrak.assembly.PatternJourney.derive(flows);
                if (success == null || success.isEmpty()) {
                    success = steps.get(steps.size() - 1).produces();
                }
                if (intent == null || intent.isBlank()) {
                    intent = pattern.getName();
                }
            } else {
                steps = steps.stream().map(s -> s.coveringIn(ref)).toList();
            }
        } else if (steps == null || steps.isEmpty()) {
            throw new IllegalArgumentException("Send the journey's steps, or name the transactionPattern (TXP-…) "
                    + "EdrakQi derives them from.");
        }
        var eal = com.isc.edrak.assembly.Journey.eal(experience.getCode(), newest.getVersion(), intent, principles,
                preconditions, steps, success);
        var proposal = proposeAssembly(eal, classification,
                ownerFunction == null || ownerFunction.isBlank() ? newest.getOwnerFunction() : ownerFunction, caller);
        storyboards.save(proposal.assembly(), proposal.version(),
                com.isc.edrak.assembly.Journey.storyboard(intent, steps), caller.subject());
        Map<String, Object> coverage = null;
        var coverageSaid = "";
        if (pattern != null) {
            var covering = steps.stream().map(s -> new com.isc.edrak.assembly.PatternJourney.Covering(s.id(), s.actor(),
                    s.label(), s.covers())).toList();
            var flowCoverage = com.isc.edrak.assembly.PatternJourney.coverage(flows, covering);
            coverage = com.isc.edrak.assembly.PatternJourney.report(pattern.getPattern().getPublicId(),
                    pattern.getVersion(), pattern.getState().name(), flowCoverage);
            var open = com.isc.edrak.assembly.PatternJourney.uncovered(flowCoverage);
            coverageSaid = open.isEmpty()
                    ? " Every flow of " + pattern.getPattern().getPublicId() + " is carried by a step."
                    : " " + open.size() + " flow(s) of " + pattern.getPattern().getPublicId() + " are carried by no "
                    + "step (patternCoverage.uncovered): add a step for each, or say which step carries it in covers. "
                    + "The experience is not ready to build while a confirmed pattern's flow is uncovered (ADR-087).";
        }
        if (!proposal.valid()) {
            // A design the validator refuses is not yet one to explain.
            return new AssemblyProposal(proposal.assembly(), proposal.version(), proposal.state(), proposal.valid(),
                    proposal.validation(), proposal.constitution(), proposal.next() + coverageSaid,
                    proposal.correlationId(), null, coverage);
        }
        var gapNotes = describeCapabilityGaps(experience, steps);
        var decision = draftCompositionDecision(experience, newest, proposal, steps, success, principles, why,
                gapNotes, caller);
        return new AssemblyProposal(proposal.assembly(), proposal.version(), proposal.state(), proposal.valid(),
                proposal.validation(), proposal.constitution(),
                proposal.next() + " EdrakQi drafted " + decision + ", the decision that says why it is composed this "
                        + "way; the Constitution asks for it confirmed beside the journey (ADR-084)."
                        + (gapNotes.isEmpty() ? "" : " Each declared gap is filed as ISC's demand ("
                        + String.join(", ", gapNotes.values().stream().map(n -> n.split(",")[0]).toList())
                        + "); it waits for a person of ISC to name its route and owner (ADR-086).")
                        + coverageSaid,
                proposal.correlationId(), decision, coverage);
    }

    /**
     * ADR-084: the journey brings the decision {@code explain-preserve-trust} asks for, drafted by EdrakQi
     * from the record and PROPOSED. A new journey's draft supersedes EdrakQi's earlier one still waiting.
     */
    private String draftCompositionDecision(com.isc.edrak.experience.Experience experience,
                                            com.isc.edrak.experience.ExperienceVersion newest,
                                            AssemblyProposal proposal, List<com.isc.edrak.assembly.Journey.Step> steps,
                                            List<String> success, List<String> principles, String why,
                                            Map<String, String> gapNotes, CallerIdentity caller) {
        var earlier = decisionService.proposedForExperience(experience.getId()).stream()
                .filter(d -> com.isc.edrak.assembly.CompositionDecision.DRAFTED_BY.equals(d.getCreatedBy())
                        && d.getTitle().startsWith(com.isc.edrak.assembly.CompositionDecision.TITLE_PREFIX))
                .findFirst().map(com.isc.edrak.decision.DecisionRecord::getPublicId).orElse(null);
        var source = evidence.getIfAvailable();
        var pains = source == null ? List.<Map<String, Object>>of() : source.confirmedPains(experience.getId());
        // Only governed areas: an ungoverned code would refuse the draft, and the journey is already recorded.
        var ungoverned = domainRegistry.ungovernedCodes(newest.getDomainCodes());
        var areas = newest.getDomainCodes().stream().filter(c -> !ungoverned.contains(c)).toList();
        var command = com.isc.edrak.assembly.CompositionDecision.draft(new com.isc.edrak.assembly.CompositionDecision.Inputs(
                experience.getPublicId(), newest.getName(), areas, newest.getClassification(),
                newest.getOwnerFunction(), proposal.assembly(), proposal.version(), steps, success, principles,
                pains, why, caller.subject(), earlier), gapNotes);
        return decisionService.record(command,
                CallerIdentity.system(com.isc.edrak.assembly.CompositionDecision.DRAFTED_BY)).getPublicId();
    }

    /** ADR-086: where a journey's declared gaps become ISC's demand. Optional, so the journey stands without it. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGapService> capabilityGaps;

    @org.springframework.beans.factory.annotation.Autowired
    void setCapabilityGaps(
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGapService> capabilityGaps) {
        this.capabilityGaps = capabilityGaps;
    }

    /**
     * ADR-086: the gaps the assembly filed take the journey's own words for what is missing (the step's action and
     * what it brings about). Returns, per gap step, its GAP- id and who closes it, for the composition decision.
     */
    private Map<String, String> describeCapabilityGaps(com.isc.edrak.experience.Experience experience,
                                                       List<com.isc.edrak.assembly.Journey.Step> steps) {
        var service = capabilityGaps == null ? null : capabilityGaps.getIfAvailable();
        if (service == null) {
            return Map.of();
        }
        var words = new java.util.LinkedHashMap<String, String>();
        for (var s : steps) {
            if (s.gap()) {
                words.put(s.id(), s.label() + " (brings about " + String.join(", ", s.produces()) + ")");
            }
        }
        service.describe(experience.getId(), words);
        var filed = service.byStep(experience.getId());
        var notes = new java.util.LinkedHashMap<String, String>();
        for (var key : words.keySet()) {
            var gap = filed.get(key);
            if (gap == null || gap.getState() == com.isc.edrak.capabilitygap.CapabilityGap.State.WITHDRAWN) {
                continue;
            }
            notes.put(key, gap.getPublicId() + ", " + switch (gap.getState()) {
                case ACCEPTED, RESOLVED -> com.isc.edrak.capabilitygap.CapabilityGuarantee.routeWords(gap.getRoute())
                        + ", owned by " + gap.getOwnerFunction();
                case DECLINED -> "declined by " + gap.getDecidedBy() + ": the experience has to change";
                default -> "open: a person of ISC names who builds or acquires it, and who owns it";
            });
        }
        return notes;
    }

    private List<ConstitutionalNote> constitutionalAdvice(com.isc.edrak.assembly.AssemblyVersion version,
                                                          CallerIdentity caller) {
        try {
            var experience = experienceRepository.findById(version.getAssembly().getExperienceId()).orElse(null);
            if (experience == null) {
                return List.of();
            }
            return this.critic.advise(experience.getPublicId(), caller).stream()
                    .map(found -> new ConstitutionalNote(found.principleCode(), found.severity(),
                            found.step(), found.message()))
                    .toList();
        } catch (RuntimeException noAdvice) {
            // Advice that cannot be produced is no advice, never a lost proposal.
            return List.of();
        }
    }

    /**
     * How an experience stands to the rest of the portfolio.
     *
     * <p>An agent reading one experience could previously see everything about
     * it and nothing around it, so it could propose a remedy to a step three
     * other experiences depend on without knowing they existed. This is
     * derived, never declared: what the steps require and produce, matched
     * against what every other confirmed assembly requires and produces.
     *
     * <p>Added to the answer rather than to the question: the 27-tool contract
     * names the tools and what they take, and this changes neither.
     *
     * @param dependsOn     outcomes this experience needs and another makes
     * @param ingredientOf  experiences that need something this one makes — a
     *                      change here reaches all of them
     */
    public record Standing(List<Depends> dependsOn, List<Feeds> ingredientOf) {

        static final Standing NONE = new Standing(List.of(), List.of());

        public record Depends(String outcome, String experienceCode, String experiencePublicId, String stepKey) {
        }

        public record Feeds(String experienceCode, String experiencePublicId, String outcome,
                            boolean declaredAsPrecondition) {
        }
    }

    /**
     * What has happened to an experience, as opposed to what it says.
     *
     * <p>Critique, episode and learning records were accumulating where no read
     * surface could reach them. An agent auditing an experience — or continuing
     * one — could see its design and none of its life: not that it had been
     * critiqued and what was found, not that it had been run and how those runs
     * ended. §25 asked whether that belongs in a new tool or an existing one;
     * it belongs here, because "tell me about this experience" is one question
     * and answering half of it in a second tool would make every caller ask
     * twice.
     */
    public record ExperienceHistory(List<CritiqueSummary> critiques,
                                    List<ValidationStep> validations,
                                    EpisodeDigest episodes) {
    }

    /**
     * One critique, as a summary rather than its findings.
     *
     * <p>The findings are long and the counts are what a reader scans for. What
     * matters as much is {@code principlesDeferred}: a critique with no
     * violations is not a clean bill of health, and a summary that omitted the
     * deferred principles would read like one.
     */
    public record CritiqueSummary(String canonicalPublicId, long experienceVersion,
                                  int violations, int advisories,
                                  List<String> principlesChecked,
                                  List<String> principlesDeferred,
                                  String requestedBy, String createdAt) {
    }

    /**
     * What running this experience has shown, counted rather than listed.
     *
     * @param terminalSteps where runs stopped when they did not finish. This is
     *                      what turns "people abandon onboarding" into something
     *                      a designer can act on
     * @param environments  which environments the evidence comes from. Named
     *                      because evidence from a test environment must not be
     *                      read as production behaviour, and a digest that hid
     *                      the difference would invite exactly that
     */
    public record EpisodeDigest(int recorded, Map<String, Long> byStatus,
                                Map<String, Long> terminalSteps,
                                Map<String, Long> environments, String mostRecentStart) {
    }

    public record PatternDetail(String canonicalPublicId, String code, long version, String name,
                                String summary, String applicability, List<String> capabilityRefs,
                                List<String> principleCodes, List<String> domainCodes,
                                String classification, int authorityLevel, String correlationId) {
    }

    public record ConstitutionResult(List<RecallResponse.RecalledPrinciple> principles,
                                     String correlationId) {
    }

    public record AssemblyDetail(AssemblyExplanationService.AssemblyExplanation assembly,
                                 String correlationId) {
    }

    /**
     * {@code edrak.get_assembly}: the exact assembly, explained.
     *
     * <p>The M8 definition of done. Retrieving the composition is the easy
     * half; the explanation is what stops an agent removing a step it cannot
     * see a reason for, when the reason is a decision someone took deliberately
     * and it is still true.
     */
    @Transactional(readOnly = true)
    public AssemblyExplanationService.AssemblyExplanation getAssembly(String reference,
                                                                      Long version,
                                                                      CallerIdentity caller) {
        return explanationService.explain(reference, version, caller);
    }

    /**
     * {@code edrak.critique_experience}: what does the Constitution say about
     * this design?
     *
     * <p>Section 24 puts this in the acceptance flow — "Experience Critic
     * evaluates Constitution/policy violations" — between an assembly being
     * selected and an authority confirming it. The findings are for the person
     * who confirms, not a gate that decides for them.
     */
    @Transactional
    public com.isc.edrak.critic.CritiqueReport critiqueExperience(String reference, Long version,
                                                                  CallerIdentity caller) {
        return critic.critique(reference, version, caller);
    }

    /**
     * {@code edrak.record_episode}: what happened when this actually ran.
     *
     * <p>Recorded, not proposed. An episode is an observation, and asking a
     * validator to confirm it would be asking them to attest to a fact they
     * were not present for. What replaces approval is attribution: the episode
     * names who recorded it, and nothing can edit it afterwards.
     */
    @Transactional
    public EpisodeResult recordEpisode(com.isc.edrak.episode.RecordEpisodeCommand command,
                                       CallerIdentity caller) {
        return recordEpisode(command, null, caller);
    }

    /**
     * The same, as a run of a delivered build (ADR-089): the episode and its link to the BLD commit together, so a
     * build that is not delivered, or is of another experience, refuses the whole run.
     */
    @Transactional
    public EpisodeResult recordEpisode(com.isc.edrak.episode.RecordEpisodeCommand command, String buildRef,
                                       CallerIdentity caller) {
        return recordEpisode(command, buildRef, null, null, null, caller);
    }

    /**
     * The same, as ADR-106 has it: a run an agent reports as FAILED or ABANDONED opens a pain revelation request
     * (PRR-) addressed to that agent, in the same transaction, and the answer names it.
     *
     * @param failedFor     whom it failed, a persona code only (owner, Q2); null for none
     * @param whatWentWrong one or two sentences in the agent's words; null for none
     * @param sessionId     the agent's session the request is also told in; null for none
     */
    @Transactional
    public EpisodeResult recordEpisode(com.isc.edrak.episode.RecordEpisodeCommand command, String buildRef,
                                       String failedFor, String whatWentWrong, String sessionId,
                                       CallerIdentity caller) {
        var episode = episodeService.record(command, caller);
        String linked = null;
        if (buildRef != null && !buildRef.isBlank()) {
            if (buildDelivery == null || buildDelivery.getIfAvailable() == null) {
                throw new IllegalStateException("Builds are not wired here; record the run without buildRef.");
            }
            buildDelivery.getObject().linkEpisode(buildRef, episode.getPublicId(), episode.getExperienceId(), caller);
            linked = buildRef.strip().toUpperCase(java.util.Locale.ROOT);
        }
        com.isc.edrak.pain.revelation.PainRevelations.Opened revelation = null;
        var revelations = this.revelations == null ? null : this.revelations.getIfAvailable();
        if (revelations != null) {
            // The request names the experience by its EXP- id, whatever code the run was reported under.
            revelation = revelations.open(episode, null, failedFor, whatWentWrong, sessionId, caller);
        }
        return new EpisodeResult(episode.getPublicId(), episode.getStatus().name(),
                episode.getExperienceVersion(), episode.getAssemblyVersion(),
                episode.getMeasurements().size(), CorrelationId.current(), linked, revelation);
    }

    /** ADR-106: a failed run opens a pain revelation request. Field-injected, as buildDelivery is. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.pain.revelation.PainRevelations> revelations;

    /** ADR-089: a run may be of a delivered build. Field-injected so the constructor every caller uses is unchanged. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.review.BuildDeliveryService> buildDelivery;

    /**
     * {@code edrak.propose_learning}: what the evidence suggests.
     *
     * <p>The result is PROPOSED, always. Section 22 is explicit — "no automatic
     * truth promotion" — and there is no argument from the weight of evidence
     * that changes it: a learning goes beyond what was observed, and that
     * inference is the thing an enterprise should not automate.
     */
    @Transactional
    public LearningResult proposeLearning(com.isc.edrak.learning.ProposeLearningCommand command,
                                          CallerIdentity caller) {
        return proposeLearning(command, List.of(), List.of(), caller);
    }

    /** The same, citing evidence beyond its episodes (ADR-036). */
    @Transactional
    public LearningResult proposeLearning(com.isc.edrak.learning.ProposeLearningCommand command,
                                          List<String> sourceFragmentIds, List<String> sourceQuotes,
                                          CallerIdentity caller) {
        var origin = caller.isAgent()
                ? com.isc.edrak.learning.LearningOrigin.AGENT_PROPOSED
                : com.isc.edrak.learning.LearningOrigin.HUMAN_PROPOSED;
        var learning = learningService.propose(command, origin, caller);
        citations.cite(ObjectSourceRef.LEARNING_VERSION, learning.getId(),
                learning.getLearning().getPublicId(), learning.getVersion(),
                sourceFragmentIds, sourceQuotes, caller);
        return new LearningResult(learning.getLearning().getPublicId(), learning.getVersion(),
                learning.getState().name(),
                learning.getEvidence().stream()
                        .map(com.isc.edrak.episode.Episode::getPublicId).toList(),
                CorrelationId.current());
    }

    /**
     * {@code edrak.recall_experience}: which experiences serve this intent, and
     * everything governing them (section 16).
     *
     * <p>Distinct from {@code find_similar_experiences}, and the difference is
     * worth stating because two tools that look alike get used interchangeably.
     * {@code find_similar} answers a designer's question — "what have we built
     * that resembles this?" — and returns a ranked list with similarity
     * factors. This answers a runtime's question: "we are about to serve this
     * person; what does the enterprise already know about doing that?" So it
     * returns the experiences <em>with</em> the patterns they instantiate, the
     * principles binding on them, the decisions taken about them and the
     * learnings drawn from running them.
     *
     * <p>The learnings are the part an agent must not be allowed to miss.
     * Section 24 closes on exactly this: "future requests retrieve the learned
     * experience instead of starting from zero." An agent that finds the prior
     * experience but not what was learned from running it will cheerfully
     * rebuild the version that did not work.
     */
    @Transactional
    public ExperienceRecallResult recallExperience(String intent, List<String> personas,
                                                   List<String> principles, List<String> domains,
                                                   Integer limit, CallerIdentity caller) {
        return recallExperience(intent, personas, principles, domains, limit, false, caller);
    }

    /**
     * The same recall, reaching working memory as well when asked (ADR-033).
     * A proposed experience returned here brings its proposed decisions and
     * learnings with it — semanticize the entry point, traverse the governed
     * relationships afterwards — and every one of them says PROPOSED.
     */
    @Transactional
    public ExperienceRecallResult recallExperience(String intent, List<String> personas,
                                                   List<String> principles, List<String> domains,
                                                   Integer limit, boolean includeProposed,
                                                   CallerIdentity caller) {
        var query = new SimilarExperienceQuery(intent, null, List.of(),
                personas == null ? List.of() : personas,
                principles == null ? List.of() : principles,
                domains == null ? List.of() : domains,
                limit == null ? 0 : limit, includeProposed);
        var matches = experienceRecallService.findSimilar(query, caller);
        var workingMemory = includeProposed && caller.mayReadProposals();

        return new ExperienceRecallResult(
                matches,
                includeProposed ? List.of() : alreadyBegun(query, matches, caller),
                contextAssembler.patternsFor(matches),
                contextAssembler.principlesFor(matches),
                contextAssembler.decisionsFor(matches, workingMemory, caller),
                contextAssembler.learningsFor(matches, workingMemory, caller),
                CorrelationId.current());
    }

    /**
     * {@code edrak.get_capability_context}: what this capability has been used
     * for, and what is known about using it (sections 15 and 16).
     *
     * <p>Section 15 draws the line this tool sits on. The Capability Registry
     * says what the capability is and how to call it; Edrak says where it was
     * used, what governed it, what was decided about it, what was learned from
     * running it, and — since CC-8 — what it does and does not compose with.
     * An agent that asks the Registry alone gets a contract; asking this as
     * well is the difference between knowing how to call something and knowing
     * whether to.
     *
     * <p>The compatibility declarations are the half a contract cannot supply.
     * Two capabilities can both satisfy their published contracts and still
     * fail together, and that is knowledge only the enterprise that ran them
     * has.
     */
    @Transactional
    public CapabilityContext getCapabilityContext(String reference, CallerIdentity caller) {
        var capability = capabilityRepository.findByRegistryId(reference)
                .or(() -> capabilityRepository.findByPublicId(reference))
                .orElseThrow(() -> new com.isc.edrak.capabilitycontext.CapabilityNotFoundException(
                        reference));

        // Experiences that compose it. Read through the recall service so the
        // clearance gate and the read audit are the same ones every other route
        // to an experience passes through.
        var query = new SimilarExperienceQuery(null, null, List.of(capability.getRegistryId()),
                List.of(), List.of(), List.of(), 50);
        var experiences = experienceRecallService.findSimilar(query, caller);

        var compatibility = compatibilityService.confirmedFor(capability.getRegistryId()).stream()
                .map(declaration -> new CapabilityCompatibilityNote(
                        declaration.getPublicId(),
                        declaration.getLeft().getRegistryId().equals(capability.getRegistryId())
                                ? declaration.getRight().getRegistryId()
                                : declaration.getLeft().getRegistryId(),
                        declaration.getKind().name(),
                        declaration.getReason(),
                        declaration.getConditions(),
                        declaration.getAuthorityLevel()))
                .toList();

        auditService.recordAllowed(caller, "TOOL_INVOKED", OBJECT_TOOL,
                capability.getId(), capability.getPublicId(), null,
                Map.of("tool", TOOL_GET_CAPABILITY_CONTEXT,
                        "capability", capability.getRegistryId(),
                        "experiences", experiences.size()));

        return new CapabilityContext(
                capability.getPublicId(),
                capability.getRegistryId(),
                capability.getName(),
                capability.getDescription(),
                capability.getOwnerFunction(),
                capability.getClassification().name(),
                capability.getRegistrySource(),
                capability.getRegistryVersion(),
                experiences,
                contextAssembler.decisionsFor(experiences, caller),
                contextAssembler.learningsFor(experiences, caller),
                contextAssembler.principlesFor(experiences),
                compatibility,
                CorrelationId.current());
    }

    /**
     * {@code edrak.propose_experience}: how the enterprise might treat a person
     * (sections 12 and 16).
     *
     * <p>PROPOSED, always, and for a sharper reason than knowledge. Knowledge
     * states what the enterprise believes; an experience states how it intends
     * to treat someone — what will run, what they will be asked, what they are
     * left with. Section 2 is not ambiguous about who decides that.
     *
     * <p>Idempotent on {@code requestId}, like every write tool here. A retry
     * that produced a second version would leave a validator with two
     * proposals to compare and no way to tell they were the same one.
     */
    @Transactional
    public ProposeResult proposeExperience(String requestId,
                                           com.isc.edrak.experience.ProposeExperienceCommand
                                                   command,
                                           CallerIdentity caller) {
        return proposeExperience(requestId, command, List.of(), List.of(), caller);
    }

    /**
     * The same, citing the evidence the proposal rests on (ADR-036): source
     * fragment ids, or the speaker's verbatim words to be bound to the
     * statements of the sealed transcript.
     */
    @Transactional
    public ProposeResult proposeExperience(String requestId,
                                           com.isc.edrak.experience.ProposeExperienceCommand
                                                   command,
                                           List<String> sourceFragmentIds, List<String> sourceQuotes,
                                           CallerIdentity caller) {
        return proposeExperience(requestId, command, sourceFragmentIds, sourceQuotes, null, caller);
    }

    /**
     * The same, superseding the pending version the person corrected (ADR-081, decision 2): it is withdrawn on their
     * words and this one proposed, in this transaction, or neither.
     */
    @Transactional
    public ProposeResult proposeExperience(String requestId,
                                           com.isc.edrak.experience.ProposeExperienceCommand
                                                   command,
                                           List<String> sourceFragmentIds, List<String> sourceQuotes,
                                           com.isc.edrak.withdrawal.Supersedes supersedes,
                                           CallerIdentity caller) {
        requireProposeScope(caller);
        var session = com.isc.edrak.session.OriginSession.current();
        var payload = supersedes == null
                ? ToolReplay.hash(TOOL_PROPOSE_EXPERIENCE, String.valueOf(command), sourceFragmentIds, sourceQuotes)
                : ToolReplay.hash(TOOL_PROPOSE_EXPERIENCE, String.valueOf(command), sourceFragmentIds, sourceQuotes,
                        String.valueOf(supersedes));
        var existing = ToolReplay.sameCall(invocationRepository.findByCallerSubjectAndToolNameAndRequestId(
                caller.subject(), TOOL_PROPOSE_EXPERIENCE, requestId), requestId, session, payload);
        if (existing.isPresent()) {
            var replayed = existing.get();
            return new ProposeResult(replayed.getResultPublicId(), replayed.getResultVersion(),
                    "PROPOSED", true, replayed.getCorrelationId(), null, capabilityWarnings(command.capabilityRefs()));
        }

        var proposed = experienceLifecycle.propose(command, supersedes, caller);
        citations.cite(ObjectSourceRef.EXPERIENCE_VERSION, proposed.getId(),
                proposed.getExperience().getPublicId(), proposed.getVersion(),
                sourceFragmentIds, sourceQuotes, caller);
        invocationRepository.save(new ToolInvocation(
                requestId, TOOL_PROPOSE_EXPERIENCE, caller.subject(), caller.agentId(),
                proposed.getExperience().getPublicId(), proposed.getVersion(),
                CorrelationId.current(), clock.instant(), session, payload));

        return new ProposeResult(proposed.getExperience().getPublicId(), proposed.getVersion(),
                proposed.getState().name(), false, CorrelationId.current(), null,
                capabilityWarnings(proposed.getCapabilityRefs()));
    }

    /** ADR-086: what the register says about the capabilities an experience names; optional on the surface. */
    private com.isc.edrak.capabilitycontext.CapabilityStandings capabilityStandings;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCapabilityStandings(com.isc.edrak.capabilitycontext.CapabilityStandings capabilityStandings) {
        this.capabilityStandings = capabilityStandings;
    }

    private List<String> capabilityWarnings(List<String> refs) {
        return capabilityStandings == null ? List.of() : capabilityStandings.warnings(refs);
    }

    /**
     * {@code edrak.record_decision}: what was decided, and what was turned down
     * (sections 6.1, 12 and 16).
     *
     * <p>Recorded as PROPOSED and confirmed by an authority, unlike an episode.
     * An episode is an observation nobody can dispute; a decision is a claim
     * that this is what the enterprise decided, and an agent asserting that
     * unilaterally is the failure section 2 exists to prevent.
     *
     * <p>The alternatives are the half of a decision record that gets dropped
     * first and matters most. A record naming only the chosen option tells a
     * later reader what was done and nothing about what was considered, so the
     * next team rediscovers the rejected option and its reasons from scratch.
     */
    @Transactional
    public DecisionResult recordDecision(String requestId,
                                         com.isc.edrak.decision.RecordDecisionCommand command,
                                         CallerIdentity caller) {
        return recordDecision(requestId, command, List.of(), List.of(), caller);
    }

    /** The same, citing evidence (ADR-036). */
    @Transactional
    public DecisionResult recordDecision(String requestId,
                                         com.isc.edrak.decision.RecordDecisionCommand command,
                                         List<String> sourceFragmentIds, List<String> sourceQuotes,
                                         CallerIdentity caller) {
        requireProposeScope(caller);
        var session = com.isc.edrak.session.OriginSession.current();
        var payload = ToolReplay.hash(TOOL_RECORD_DECISION, String.valueOf(command), sourceFragmentIds,
                sourceQuotes);
        var existing = ToolReplay.sameCall(invocationRepository.findByCallerSubjectAndToolNameAndRequestId(
                caller.subject(), TOOL_RECORD_DECISION, requestId), requestId, session, payload);
        if (existing.isPresent()) {
            var replayed = existing.get();
            var recorded = decisionService.require(replayed.getResultPublicId());
            return new DecisionResult(recorded.getPublicId(), recorded.getState().name(),
                    recorded.getAlternatives().size(), recorded.getContentHash(), true,
                    replayed.getCorrelationId());
        }

        var decision = decisionService.record(command, caller);
        citations.cite(ObjectSourceRef.DECISION, decision.getId(),
                decision.getPublicId(), null, sourceFragmentIds, sourceQuotes, caller);
        invocationRepository.save(new ToolInvocation(
                requestId, TOOL_RECORD_DECISION, caller.subject(), caller.agentId(),
                decision.getPublicId(), null, CorrelationId.current(), clock.instant(), session, payload));

        return new DecisionResult(decision.getPublicId(), decision.getState().name(),
                decision.getAlternatives().size(), decision.getContentHash(), false,
                CorrelationId.current());
    }

    /**
     * @param learnings what running these experiences taught, which section 24
     *                  makes the reason this tool exists
     */
    public record ExperienceRecallResult(
            List<ExperienceRecallService.SimilarExperience> experiences,
            List<AlreadyBegun> alreadyBegun,
            List<RecallResponse.RecalledPattern> patterns,
            List<RecallResponse.RecalledPrinciple> constraints,
            List<RecallResponse.RecalledDecision> decisions,
            List<RecallResponse.RecalledLearning> learnings,
            String correlationId) {
    }

    /**
     * @param compatibility what this composes with, and what it does not — the
     *                      half a published contract cannot supply
     */
    public record CapabilityContext(String canonicalPublicId, String registryId, String name,
                                    String description, String ownerFunction,
                                    String classification, String registrySource,
                                    String registryVersion,
                                    List<ExperienceRecallService.SimilarExperience> usedIn,
                                    List<RecallResponse.RecalledDecision> decisions,
                                    List<RecallResponse.RecalledLearning> learnings,
                                    List<RecallResponse.RecalledPrinciple> constitution,
                                    List<CapabilityCompatibilityNote> compatibility,
                                    String correlationId) {
    }

    /**
     * @param withCapability the other capability, always the one that is not
     *                       the subject of the query, so a caller never has to
     *                       work out which end it asked about
     */
    public record CapabilityCompatibilityNote(String canonicalPublicId, String withCapability,
                                              String kind, String reason,
                                              List<String> conditions, int authorityLevel) {
    }

    /**
     * @param alternatives how many rejected options the record carries. Zero is
     *                     worth seeing: it usually means the record was written
     *                     after the fact.
     * @param replayed     true when a retry returned the original record rather
     *                     than writing a second one
     */
    public record DecisionResult(String canonicalPublicId, String state, int alternatives,
                                 String contentHash, boolean replayed, String correlationId) {
    }

    /** @param buildRef the delivered build this was a run of (ADR-089), or null */
    public record EpisodeResult(String canonicalPublicId, String status, long experienceVersion,
                                Long assemblyVersion, int measurements, String correlationId, String buildRef,
                                @com.fasterxml.jackson.annotation.JsonProperty(required = false)
                                com.isc.edrak.pain.revelation.PainRevelations.Opened painRevelationRequest) {

        public EpisodeResult(String canonicalPublicId, String status, long experienceVersion, Long assemblyVersion,
                             int measurements, String correlationId, String buildRef) {
            this(canonicalPublicId, status, experienceVersion, assemblyVersion, measurements, correlationId, buildRef,
                    null);
        }
    }

    /**
     * @param state always PROPOSED. Named in the result so a caller cannot
     *              mistake a successful proposal for an accepted one.
     */
    public record LearningResult(String canonicalPublicId, long version, String state,
                                 List<String> evidenceEpisodes, String correlationId) {
    }
}
