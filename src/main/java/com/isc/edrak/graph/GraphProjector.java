package com.isc.edrak.graph;

import com.isc.edrak.assembly.AssemblyVersionRepository;
import com.isc.edrak.capabilitycontext.CapabilityReferenceRepository;
import com.isc.edrak.constitution.ConstitutionVersionRepository;
import com.isc.edrak.decision.DecisionRecordRepository;
import com.isc.edrak.episode.EpisodeRepository;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.learning.LearningVersionRepository;
import com.isc.edrak.knowledge.KnowledgeEntryRepository;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.outbox.ProjectionState;
import com.isc.edrak.outbox.ProjectionStateRepository;
import com.isc.edrak.outbox.ProjectionStatus;
import com.isc.edrak.outbox.ProjectionTarget;
import com.isc.edrak.pattern.ExperiencePatternVersionRepository;
import com.isc.edrak.outcome.OutcomeDefinitionVersionRepository;
import com.isc.edrak.persona.PersonaVersion;
import com.isc.edrak.persona.PersonaVersionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/**
 * Projects canonical objects and relationships into the graph (specification
 * sections 10.3 and 18).
 *
 * <p>Built the same way as the semantic projector, and deliberately so: it
 * reads current canonical state rather than applying the event as a delta, so
 * it is idempotent, insensitive to event order, and the incremental path and
 * the rebuild are the same code.
 *
 * <p>Only what default recall may see is drawn — confirmed knowledge, confirmed
 * relationships. A rejected edge left in the graph would let a traversal reach a
 * claim the enterprise declined.
 */
@Service
public class GraphProjector {

    private static final Logger log = LoggerFactory.getLogger(GraphProjector.class);

    private final KnowledgeEntryRepository entryRepository;
    private final KnowledgeVersionRepository versionRepository;
    private final CapabilityReferenceRepository capabilityRepository;
    private final ExperienceVersionRepository experienceVersionRepository;
    private final AssemblyVersionRepository assemblyVersionRepository;
    private final EpisodeRepository episodeRepository;
    private final LearningVersionRepository learningVersionRepository;
    private final ExperiencePatternVersionRepository patternVersionRepository;
    private final PersonaVersionRepository personaVersionRepository;
    private final OutcomeDefinitionVersionRepository outcomeVersionRepository;
    private final ConstitutionVersionRepository constitutionVersionRepository;
    private final DecisionRecordRepository decisionRepository;
    private final KnowledgeRelationshipRepository relationshipRepository;
    private final ProjectionStateRepository projectionStateRepository;
    private final CognitiveGraph graph;
    private final java.time.Clock clock;
    private final com.isc.edrak.component.ComponentVersionRepository componentVersionRepository;
    private final com.isc.edrak.component.ComponentCompositionRepository compositionRepository;
    private final com.isc.edrak.opportunity.OpportunityStore opportunityStore;
    private final com.isc.edrak.experience.ExperienceRepository experienceRepository;
    private final com.isc.edrak.constitution.ConstitutionPrincipleRepository principleRepository;

    public GraphProjector(KnowledgeEntryRepository entryRepository,
                          KnowledgeVersionRepository versionRepository,
                          CapabilityReferenceRepository capabilityRepository,
                          ExperienceVersionRepository experienceVersionRepository,
                          AssemblyVersionRepository assemblyVersionRepository,
                          EpisodeRepository episodeRepository,
                          LearningVersionRepository learningVersionRepository,
                          ExperiencePatternVersionRepository patternVersionRepository,
                          PersonaVersionRepository personaVersionRepository,
                          OutcomeDefinitionVersionRepository outcomeVersionRepository,
                          ConstitutionVersionRepository constitutionVersionRepository,
                          DecisionRecordRepository decisionRepository,
                          KnowledgeRelationshipRepository relationshipRepository,
                          ProjectionStateRepository projectionStateRepository,
                          CognitiveGraph graph,
                          java.time.Clock clock,
                          com.isc.edrak.component.ComponentVersionRepository componentVersionRepository,
                          com.isc.edrak.component.ComponentCompositionRepository compositionRepository,
                          com.isc.edrak.opportunity.OpportunityStore opportunityStore,
                          com.isc.edrak.experience.ExperienceRepository experienceRepository,
                          com.isc.edrak.constitution.ConstitutionPrincipleRepository principleRepository) {
        this.principleRepository = principleRepository;
        this.entryRepository = entryRepository;
        this.versionRepository = versionRepository;
        this.capabilityRepository = capabilityRepository;
        this.experienceVersionRepository = experienceVersionRepository;
        this.assemblyVersionRepository = assemblyVersionRepository;
        this.episodeRepository = episodeRepository;
        this.learningVersionRepository = learningVersionRepository;
        this.patternVersionRepository = patternVersionRepository;
        this.personaVersionRepository = personaVersionRepository;
        this.outcomeVersionRepository = outcomeVersionRepository;
        this.constitutionVersionRepository = constitutionVersionRepository;
        this.decisionRepository = decisionRepository;
        this.relationshipRepository = relationshipRepository;
        this.projectionStateRepository = projectionStateRepository;
        this.graph = graph;
        this.clock = clock;
        this.componentVersionRepository = componentVersionRepository;
        this.compositionRepository = compositionRepository;
        this.opportunityStore = opportunityStore;
        this.experienceRepository = experienceRepository;
    }

    /**
     * Brings the graph in line with canonical state for one knowledge entry.
     */
    @Transactional
    public void projectKnowledge(UUID knowledgeEntryId) {
        var entry = entryRepository.findById(knowledgeEntryId).orElse(null);
        var confirmed = entry == null
                ? java.util.Optional.<KnowledgeVersion>empty()
                : versionRepository.findByEntryIdAndState(knowledgeEntryId, LifecycleState.CONFIRMED);

        if (confirmed.isEmpty()) {
            graph.deleteNode(CanonicalObjectType.KNOWLEDGE, knowledgeEntryId);
            recordState(knowledgeEntryId, entry == null ? null : entry.getPublicId(), 0L,
                    ProjectionStatus.REMOVED);
            return;
        }

        var version = confirmed.get();
        graph.ensureSchema();

        var properties = new LinkedHashMap<String, Object>();
        properties.put("title", version.getTitle());
        properties.put("knowledgeType", version.getEntry().getType().name());
        properties.put("classification", version.getClassification().name());
        properties.put("authorityLevel", version.getAuthorityLevel());
        properties.put("ownerFunction", version.getOwnerFunction() == null
                ? "" : version.getOwnerFunction());
        properties.put("domainCodes", version.getDomainCodes());
        properties.put("contentHash", version.getContentHash());
        // Content itself stays in PostgreSQL. The graph answers questions about
        // relationships; copying the claim into it would create a second place
        // a reader could get the text from, one that no gate protects.

        graph.mergeNode(new GraphNode(
                CanonicalObjectType.KNOWLEDGE,
                version.getEntry().getId(),
                version.getEntry().getPublicId(),
                version.getVersion(),
                properties));

        // Domains are nodes in their own right (section 10.1), so "what else is
        // in this domain" is a traversal rather than an array scan.
        for (var domain : version.getDomainCodes()) {
            projectDomain(domain);
        }
        redraw(version.getEntry().getId(), inDomain(CanonicalObjectType.KNOWLEDGE, version.getEntry().getId(),
                version.getDomainCodes()));

        recordState(version.getEntry().getId(), version.getEntry().getPublicId(),
                version.getVersion(), ProjectionStatus.PROJECTED);
    }

    @Transactional
    public void projectCapability(UUID capabilityId) {
        var capability = capabilityRepository.findById(capabilityId).orElse(null);
        if (capability == null) {
            graph.deleteNode(CanonicalObjectType.CAPABILITY, capabilityId);
            recordState(capabilityId, null, 0L, ProjectionStatus.REMOVED);
            return;
        }
        graph.ensureSchema();

        var properties = new LinkedHashMap<String, Object>();
        properties.put("registryId", capability.getRegistryId());
        properties.put("name", capability.getName());
        properties.put("ownerFunction", capability.getOwnerFunction() == null
                ? "" : capability.getOwnerFunction());
        properties.put("classification", capability.getClassification().name());

        graph.mergeNode(new GraphNode(
                CanonicalObjectType.CAPABILITY,
                capability.getId(),
                capability.getPublicId(),
                // A capability reference is a cache of someone else's record and
                // is not versioned by Edrak (section 15).
                0L,
                properties));
        recordState(capability.getId(), capability.getPublicId(), 0L, ProjectionStatus.PROJECTED);
    }

    /**
     * Projects an experience, and the personas it serves.
     *
     * <p>Only intent is drawn — name, outcomes, budget, classification. The
     * text of what the experience is for stays in PostgreSQL for the reason
     * knowledge content does: a second readable copy in the graph is a copy no
     * authority gate protects.
     */
    @Transactional
    public void projectExperience(UUID experienceId) {
        var confirmed = experienceVersionRepository
                .findByExperienceIdAndState(experienceId, LifecycleState.CONFIRMED);
        if (confirmed.isEmpty()) {
            graph.deleteNode(CanonicalObjectType.EXPERIENCE, experienceId);
            recordState(experienceId, null, 0L, ProjectionStatus.REMOVED);
            return;
        }

        var version = confirmed.get();
        graph.ensureSchema();

        var properties = new LinkedHashMap<String, Object>();
        properties.put("code", version.getExperience().getCode());
        properties.put("name", version.getName());
        properties.put("classification", version.getClassification().name());
        properties.put("authorityLevel", version.getAuthorityLevel());
        properties.put("ownerFunction", version.getOwnerFunction() == null
                ? "" : version.getOwnerFunction());
        properties.put("domainCodes", version.getDomainCodes());
        properties.put("personaCodes", version.getPersonaCodes());
        properties.put("capabilityRefs", version.getCapabilityRefs());
        properties.put("principleCodes", version.getPrincipleCodes());
        // Drawn because "which experiences cost more than N deliberate actions"
        // is a graph question the M9 critic will ask across the whole estate.
        properties.put("interactionBudget", version.getInteractionBudget() == null
                ? -1 : version.getInteractionBudget());
        properties.put("contentHash", version.getContentHash());

        graph.mergeNode(new GraphNode(
                CanonicalObjectType.EXPERIENCE,
                version.getExperience().getId(),
                version.getExperience().getPublicId(),
                version.getVersion(),
                properties));

        for (var domain : version.getDomainCodes()) {
            projectDomain(domain);
        }
        for (var persona : version.getPersonaCodes()) {
            projectPersonaByCode(persona);
        }
        redraw(version.getExperience().getId(), declaredEdges(version));
        // ADR-106: a pain revealed in it before it was confirmed now has its FELT_IN endpoint.
        if (revelationJdbc != null) {
            for (var request : revelationJdbc.queryForList("select id from pain_revelation_request "
                    + "where experience_id = ? and state = 'ANSWERED'", UUID.class, version.getExperience().getId())) {
                projectRevelation(request);
            }
        }

        recordState(version.getExperience().getId(), version.getExperience().getPublicId(),
                version.getVersion(), ProjectionStatus.PROJECTED);
    }

    @Transactional
    public void projectPattern(UUID patternId) {
        var confirmed = patternVersionRepository
                .findByPatternIdAndState(patternId, LifecycleState.CONFIRMED);
        if (confirmed.isEmpty()) {
            graph.deleteNode(CanonicalObjectType.EXPERIENCE_PATTERN, patternId);
            recordState(patternId, null, 0L, ProjectionStatus.REMOVED);
            return;
        }

        var version = confirmed.get();
        graph.ensureSchema();

        var properties = new LinkedHashMap<String, Object>();
        properties.put("code", version.getPattern().getCode());
        properties.put("name", version.getName());
        properties.put("classification", version.getClassification().name());
        properties.put("domainCodes", version.getDomainCodes());
        properties.put("capabilityRefs", version.getCapabilityRefs());
        properties.put("contentHash", version.getContentHash());

        graph.mergeNode(new GraphNode(
                CanonicalObjectType.EXPERIENCE_PATTERN,
                version.getPattern().getId(),
                version.getPattern().getPublicId(),
                version.getVersion(),
                properties));
        for (var domain : version.getDomainCodes()) {
            projectDomain(domain);
        }
        recordState(version.getPattern().getId(), version.getPattern().getPublicId(),
                version.getVersion(), ProjectionStatus.PROJECTED);
    }

    @Transactional
    public void projectPrinciple(UUID principleId) {
        var confirmed = constitutionVersionRepository
                .findByPrincipleIdAndState(principleId, LifecycleState.CONFIRMED);
        if (confirmed.isEmpty()) {
            graph.deleteNode(CanonicalObjectType.CONSTITUTION_PRINCIPLE, principleId);
            recordState(principleId, null, 0L, ProjectionStatus.REMOVED);
            return;
        }

        var version = confirmed.get();
        graph.ensureSchema();

        var properties = new LinkedHashMap<String, Object>();
        properties.put("code", version.getPrinciple().getCode());
        properties.put("title", version.getTitle());
        properties.put("classification", version.getClassification().name());
        properties.put("authorityLevel", version.getAuthorityLevel());
        properties.put("contentHash", version.getContentHash());
        // The interpretation and the normative test are the substance of the
        // principle, and stay in PostgreSQL where the M9 critic will read them
        // through the same gates as everything else.

        graph.mergeNode(new GraphNode(
                CanonicalObjectType.CONSTITUTION_PRINCIPLE,
                version.getPrinciple().getId(),
                version.getPrinciple().getPublicId(),
                version.getVersion(),
                properties));
        redrawExperiencesNaming(v -> v.getPrincipleCodes() != null
                && v.getPrincipleCodes().contains(version.getPrinciple().getCode()));
        recordState(version.getPrinciple().getId(), version.getPrinciple().getPublicId(),
                version.getVersion(), ProjectionStatus.PROJECTED);
    }

    @Transactional
    public void projectDecision(UUID decisionId) {
        var decision = decisionRepository.findById(decisionId).orElse(null);
        if (decision == null || decision.getState() != LifecycleState.CONFIRMED) {
            graph.deleteNode(CanonicalObjectType.DECISION, decisionId);
            recordState(decisionId, decision == null ? null : decision.getPublicId(), 0L,
                    ProjectionStatus.REMOVED);
            return;
        }
        graph.ensureSchema();

        var properties = new LinkedHashMap<String, Object>();
        properties.put("title", decision.getTitle());
        properties.put("classification", decision.getClassification().name());
        properties.put("authorityLevel", decision.getAuthorityLevel());
        properties.put("domainCodes", decision.getDomainCodes());
        properties.put("decidedOn", decision.getDecidedOn() == null
                ? "" : decision.getDecidedOn().toString());
        properties.put("contentHash", decision.getContentHash());

        graph.mergeNode(new GraphNode(
                CanonicalObjectType.DECISION,
                decision.getId(),
                decision.getPublicId(),
                // A decision is a historical fact, not a versioned object.
                0L,
                properties));
        for (var domain : decision.getDomainCodes()) {
            projectDomain(domain);
        }
        recordState(decision.getId(), decision.getPublicId(), 0L, ProjectionStatus.PROJECTED);
    }

    /**
     * Draws what a confirmed assembly means, in the relationships section 10.2
     * already defines.
     *
     * <p>No Assembly node label exists, and none is invented: section 10.1 does
     * not list one, and the EAL document is canonical in PostgreSQL (section
     * 6.1). What the graph gains from an assembly is the two relationships it
     * asserts — the experience is {@code ASSEMBLED_FROM} each capability it
     * composes, and a capability {@code REQUIRES} another when it needs an
     * outcome that one produces.
     *
     * <p>These are derived rather than mirrored into {@code knowledge_relationship}
     * rows. Two canonical sources for one fact would eventually disagree, and
     * the assembly is the one an authority actually confirmed. Section 10.3 is
     * satisfied either way: the edges are driven from canonical PostgreSQL
     * state and an outbox event, and the rebuild reads the assemblies back.
     *
     * <p>A step declaring a capability gap draws nothing. There is no node to
     * point at, and inventing one would put a capability in the graph that the
     * registry has never heard of — which is the untraceable state section 10.3
     * rules out, dressed up as helpfulness.
     */
    @Transactional
    public void projectAssembly(UUID assemblyId) {
        var confirmed = assemblyVersionRepository
                .findByAssemblyIdAndState(assemblyId, LifecycleState.CONFIRMED);
        if (confirmed.isEmpty()) {
            graph.deleteAssemblyEdges(assemblyId);
            recordState(assemblyId, null, 0L, ProjectionStatus.REMOVED);
            return;
        }

        var version = confirmed.get();
        graph.ensureSchema();
        graph.deleteAssemblyEdges(assemblyId);

        var experienceId = version.getAssembly().getExperienceId();
        var byKey = new java.util.HashMap<String, java.util.UUID>();
        for (var node : version.getNodes()) {
            if (node.getCapabilityId() == null) {
                continue;
            }
            byKey.put(node.getNodeKey(), node.getCapabilityId());
            graph.mergeDerivedEdge(new DerivedEdge(
                    RelationshipType.ASSEMBLED_FROM,
                    assemblyId,
                    // Two steps may use one capability; the step distinguishes.
                    "step:" + node.getNodeKey(),
                    CanonicalObjectType.EXPERIENCE, experienceId,
                    CanonicalObjectType.CAPABILITY, node.getCapabilityId(),
                    java.util.Map.of("step", node.getNodeKey(),
                            "assemblyPublicId", version.getAssembly().getPublicId(),
                            "assemblyVersion", version.getVersion())));
        }

        for (var edge : version.getEdges()) {
            var from = byKey.get(edge.getFromNodeKey());
            var to = byKey.get(edge.getToNodeKey());
            if (from == null || to == null || from.equals(to)) {
                // One end is a gap, or both steps are the same capability used
                // twice; neither is a dependency between two known capabilities.
                continue;
            }
            graph.mergeDerivedEdge(new DerivedEdge(
                    RelationshipType.REQUIRES,
                    assemblyId,
                    // The outcome is why the dependency exists, and two steps
                    // can depend on each other through more than one.
                    "outcome:%s:%s:%s".formatted(edge.getFromNodeKey(),
                            edge.getToNodeKey(), edge.getOutcome()),
                    CanonicalObjectType.CAPABILITY, to,
                    CanonicalObjectType.CAPABILITY, from,
                    java.util.Map.of("outcome", edge.getOutcome(),
                            "assemblyPublicId", version.getAssembly().getPublicId(),
                            "assemblyVersion", version.getVersion())));
        }

        recordState(assemblyId, version.getAssembly().getPublicId(), version.getVersion(),
                ProjectionStatus.PROJECTED);
        log.debug("Projected assembly {} version {}: {} steps, {} dependencies.",
                version.getAssembly().getPublicId(), version.getVersion(),
                version.getNodes().size(), version.getEdges().size());
    }

    /**
     * Draws an episode, the outcomes it measured, and its link to the
     * experience (section 10.2: {@code EXPERIENCE -[:HAS_EPISODE]-> EPISODE},
     * {@code EXPERIENCE -[:PRODUCES]-> OUTCOME}).
     *
     * <p>An episode is observed fact rather than a governed claim, so unlike
     * knowledge there is no confirmed state to wait for — it is projected as
     * soon as it is recorded. Evidence nobody can traverse to is evidence
     * nobody finds.
     *
     * <p>What is drawn is the shape, not the content: status, environment and
     * the step it stopped at. The notes stay in PostgreSQL, where the
     * classification gate reads them.
     */
    @Transactional
    public void projectEpisode(UUID episodeId) {
        var episode = episodeRepository.findById(episodeId).orElse(null);
        if (episode == null) {
            graph.deleteNode(CanonicalObjectType.EPISODE, episodeId);
            graph.deleteAssemblyEdges(episodeId);
            recordState(episodeId, null, 0L, ProjectionStatus.REMOVED);
            return;
        }
        graph.ensureSchema();
        graph.deleteAssemblyEdges(episodeId);

        var properties = new LinkedHashMap<String, Object>();
        properties.put("status", episode.getStatus().name());
        properties.put("environment", episode.getEnvironment());
        properties.put("terminalStep", episode.getTerminalStep() == null
                ? "" : episode.getTerminalStep());
        properties.put("experienceVersion", episode.getExperienceVersion());
        properties.put("assemblyVersion", episode.getAssemblyVersion() == null
                ? -1 : episode.getAssemblyVersion());
        properties.put("classification", episode.getClassification().name());
        properties.put("startedAt", episode.getStartedAt().toString());

        graph.mergeNode(new GraphNode(CanonicalObjectType.EPISODE, episode.getId(),
                episode.getPublicId(), episode.getExperienceVersion(), properties));

        graph.mergeDerivedEdge(new DerivedEdge(
                RelationshipType.HAS_EPISODE, episode.getId(), "episode",
                CanonicalObjectType.EXPERIENCE, episode.getExperienceId(),
                CanonicalObjectType.EPISODE, episode.getId(),
                java.util.Map.of("status", episode.getStatus().name(),
                        "environment", episode.getEnvironment())));

        // Section 10.2's EXPERIENCE -[:PRODUCES]-> OUTCOME. Since CC-3 the
        // Outcome node is the canonical definition rather than a hash of the
        // metric code, so it carries a real id and version as section 10.3
        // asks, and the target the enterprise committed to.
        for (var measurement : episode.getMeasurements()) {
            var definition = measurement.getDefinition();
            var outcomeId = definition.getOutcome().getId();
            var outcomeProperties = new LinkedHashMap<String, Object>();
            outcomeProperties.put("code", definition.getOutcome().getCode());
            outcomeProperties.put("name", definition.getName());
            outcomeProperties.put("unit", definition.getUnit());
            outcomeProperties.put("direction", definition.getDirection().name());
            outcomeProperties.put("target", definition.getTargetValue() == null
                    ? "" : definition.getTargetValue().toPlainString());
            graph.mergeNode(new GraphNode(CanonicalObjectType.OUTCOME, outcomeId,
                    definition.getOutcome().getPublicId(), definition.getVersion(),
                    outcomeProperties));
            graph.mergeDerivedEdge(new DerivedEdge(
                    RelationshipType.PRODUCES, episode.getId(),
                    "outcome:" + measurement.getMetricCode(),
                    CanonicalObjectType.EXPERIENCE, episode.getExperienceId(),
                    CanonicalObjectType.OUTCOME, outcomeId,
                    java.util.Map.of("value", measurement.getValue().toPlainString(),
                            "metTarget",
                            measurement.meetsTarget().map(String::valueOf).orElse("unknown"),
                            // Which standard it was held to, so a traversal can
                            // tell a run that met an old target from one that
                            // met the current one.
                            "definitionVersion",
                            String.valueOf(measurement.getOutcomeDefinitionVersion()),
                            "episode", episode.getPublicId())));
        }

        recordState(episode.getId(), episode.getPublicId(), episode.getExperienceVersion(),
                ProjectionStatus.PROJECTED);
    }

    /**
     * Draws a confirmed learning and the episodes that support it
     * (section 10.2: {@code EPISODE -[:SUPPORTS]-> LEARNING}).
     *
     * <p>Only confirmed learnings. A proposed one carries no authority, and an
     * edge to it would let a traversal reach a conclusion nobody agreed to —
     * which for a learning is worse than for anything else here, because it is
     * a claim the evidence makes look already settled.
     */
    @Transactional
    public void projectLearning(UUID learningId) {
        var confirmed = learningVersionRepository
                .findByLearningIdAndState(learningId, LifecycleState.CONFIRMED);
        if (confirmed.isEmpty()) {
            graph.deleteNode(CanonicalObjectType.LEARNING, learningId);
            graph.deleteAssemblyEdges(learningId);
            recordState(learningId, null, 0L, ProjectionStatus.REMOVED);
            return;
        }

        var version = confirmed.get();
        graph.ensureSchema();
        graph.deleteAssemblyEdges(learningId);

        var properties = new LinkedHashMap<String, Object>();
        properties.put("statement", version.getStatement());
        properties.put("origin", version.getOrigin().name());
        properties.put("classification", version.getClassification().name());
        properties.put("authorityLevel", version.getAuthorityLevel());
        properties.put("domainCodes", version.getDomainCodes());
        properties.put("evidenceCount", version.getEvidence().size());
        properties.put("contentHash", version.getContentHash());

        graph.mergeNode(new GraphNode(CanonicalObjectType.LEARNING,
                version.getLearning().getId(), version.getLearning().getPublicId(),
                version.getVersion(), properties));

        for (var episode : version.getEvidence()) {
            graph.mergeDerivedEdge(new DerivedEdge(
                    RelationshipType.SUPPORTS, learningId,
                    "evidence:" + episode.getPublicId(),
                    CanonicalObjectType.EPISODE, episode.getId(),
                    CanonicalObjectType.LEARNING, version.getLearning().getId(),
                    java.util.Map.of("episode", episode.getPublicId(),
                            "status", episode.getStatus().name())));
        }

        recordState(version.getLearning().getId(), version.getLearning().getPublicId(),
                version.getVersion(), ProjectionStatus.PROJECTED);
    }

    /**
     * Draws a confirmed component (BAIP-001 §5.1, D-2; ADR-059): the node,
     * {@code PART_OF} its domain, and {@code COMPOSES} every experience a
     * person confirmed it holds.
     *
     * <p>Both edges are derived from the component's own record, keyed on the
     * component, so the whole derivation is removed and redrawn whenever the
     * component or one of its edges changes. A component that is only proposed
     * draws nothing, and a COMPOSES edge whose experience has no node yet is
     * drawn when that experience is projected ({@link #redrawEdgesTouching}).
     * Name, boundary and owner are drawn; the expert's words stay in PostgreSQL.
     */
    @Transactional
    public void projectComponent(UUID componentId) {
        var confirmed = componentVersionRepository
                .findByComponentIdAndState(componentId, LifecycleState.CONFIRMED);
        if (confirmed.isEmpty()) {
            graph.deleteNode(CanonicalObjectType.COMPONENT, componentId);
            graph.deleteAssemblyEdges(componentId);
            recordState(componentId, null, 0L, ProjectionStatus.REMOVED);
            return;
        }
        var version = confirmed.get();
        var component = version.getComponent();
        graph.ensureSchema();
        graph.deleteAssemblyEdges(componentId);

        var properties = new LinkedHashMap<String, Object>();
        properties.put("name", version.getName());
        properties.put("domainCode", component.getDomainCode());
        properties.put("boundary", version.getBoundary() == null ? "" : version.getBoundary());
        properties.put("ownerFunction", version.getOwnerFunction() == null ? "" : version.getOwnerFunction());
        properties.put("people", version.getPeople());
        properties.put("classification", version.getClassification().name());
        properties.put("contentHash", version.getContentHash());
        graph.mergeNode(new GraphNode(CanonicalObjectType.COMPONENT, componentId, component.getPublicId(),
                version.getVersion(), properties));

        projectDomain(component.getDomainCode());
        graph.mergeDerivedEdge(new DerivedEdge(RelationshipType.PART_OF, componentId, "domain",
                CanonicalObjectType.COMPONENT, componentId,
                CanonicalObjectType.DOMAIN, DerivedNodeIds.forDomain(component.getDomainCode()),
                java.util.Map.of("componentVersion", version.getVersion())));
        var drawn = 0;
        for (var edge : compositionRepository.findByComponent(componentId)) {
            if (edge.getState() != com.isc.edrak.component.ComponentCompositionState.CONFIRMED
                    || !experienceProjected(edge.getExperience().getId())) {
                continue;
            }
            graph.mergeDerivedEdge(new DerivedEdge(RelationshipType.COMPOSES, componentId,
                    "experience:" + edge.getExperiencePublicId(),
                    CanonicalObjectType.COMPONENT, componentId,
                    CanonicalObjectType.EXPERIENCE, edge.getExperience().getId(),
                    java.util.Map.of("experience", edge.getExperiencePublicId(),
                            "confirmedBy", String.valueOf(edge.getDecidedBy()))));
            drawn++;
        }
        recordState(componentId, component.getPublicId(), version.getVersion(), ProjectionStatus.PROJECTED);
        log.debug("Projected component {} version {}: PART_OF {}, {} COMPOSES.", component.getPublicId(),
                version.getVersion(), component.getDomainCode(), drawn);
    }

    /**
     * Draws an opportunity a person qualified (BAIP-001 §12A.2, D-9; ADR-059):
     * the node, with its lifecycle state, and {@code RESTS_ON} every experience
     * its demand rests on. Only an opportunity with a CONFIRMED version is
     * drawn; a candidate is EdrakQi's proposal, and a withdrawn one is gone.
     *
     * <p>The build request (BLD-) has no node, so it is carried on the
     * Opportunity node rather than invented as one. The experts' words stay in
     * PostgreSQL; the node holds ids and counts.
     */
    @Transactional
    public void projectOpportunity(UUID opportunityId) {
        var row = opportunityStore.findById(opportunityId).orElse(null);
        var confirmed = row == null ? java.util.Optional.<com.isc.edrak.opportunity.OpportunityStore.Version>empty()
                : opportunityStore.confirmedVersion(opportunityId);
        if (confirmed.isEmpty()) {
            graph.deleteNode(CanonicalObjectType.OPPORTUNITY, opportunityId);
            graph.deleteAssemblyEdges(opportunityId);
            recordState(opportunityId, row == null ? null : row.publicId(), 0L, ProjectionStatus.REMOVED);
            return;
        }
        var version = confirmed.get();
        graph.ensureSchema();
        graph.deleteAssemblyEdges(opportunityId);

        var properties = new LinkedHashMap<String, Object>();
        properties.put("state", row.state().name());
        properties.put("domainCode", row.domainCode());
        properties.put("areas", row.areas());
        properties.put("crossDomain", row.crossDomain());
        properties.put("experience", row.experiencePublicId() + "@" + version.experienceVersion());
        properties.put("demandExperts", row.demand().get("experts") instanceof Number n ? n.intValue() : 0);
        properties.put("demandSessions", row.demand().get("sessions") instanceof Number n ? n.intValue() : 0);
        properties.put("buildRequest", row.buildRequest() == null ? "" : row.buildRequest());
        properties.put("contentHash", version.contentHash());
        graph.mergeNode(new GraphNode(CanonicalObjectType.OPPORTUNITY, opportunityId, row.publicId(),
                version.version(), properties));

        for (var experienceRef : row.experiences()) {
            var experience = experienceRepository.findByPublicId(experienceRef).orElse(null);
            if (experience == null || !experienceProjected(experience.getId())) {
                continue;
            }
            graph.mergeDerivedEdge(new DerivedEdge(RelationshipType.RESTS_ON, opportunityId,
                    "experience:" + experienceRef,
                    CanonicalObjectType.OPPORTUNITY, opportunityId,
                    CanonicalObjectType.EXPERIENCE, experience.getId(),
                    java.util.Map.of("experience", experienceRef,
                            "folded", !experienceRef.equals(row.experiencePublicId()))));
        }
        recordState(opportunityId, row.publicId(), version.version(), ProjectionStatus.PROJECTED);
    }

    /** Whether the experience has a node to draw to: its confirmed version. */
    private boolean experienceProjected(UUID experienceId) {
        return experienceVersionRepository.findByExperienceIdAndState(experienceId, LifecycleState.CONFIRMED)
                .isPresent();
    }

    @Transactional
    public void projectRelationship(UUID relationshipId) {
        var relationship = relationshipRepository.findById(relationshipId).orElse(null);
        if (relationship == null || !relationship.getState().isProjected()) {
            graph.deleteEdge(relationshipId);
            return;
        }
        graph.ensureSchema();
        var drawn = graph.mergeEdge(edgeOf(relationship));
        if (drawn) {
            log.debug("Projected relationship {} into the cognitive graph.",
                    relationship.getPublicId());
            return;
        }
        if (!graph.isAvailable()) {
            return;
        }
        // Not an error and not a success. One endpoint has no projected node
        // yet - a confirmed relationship may name a knowledge entry that is
        // still only proposed - so the edge cannot exist until that endpoint
        // is projected, and redrawEdgesTouching draws it then. What must never
        // happen again is this passing silently: the event was being marked
        // published, nothing retried it, and the edge was gone for good.
        log.info("Relationship {} is confirmed but its edge is not yet in the graph: "
                        + "{} {} -> {} {} (an endpoint has no projected node). It will be drawn "
                        + "when that endpoint is projected.",
                relationship.getPublicId(), relationship.getSourceObjectType(),
                relationship.getSourceObjectId(), relationship.getTargetObjectType(),
                relationship.getTargetObjectId());
    }

    /**
     * Draws the confirmed relationships that touch a node which has just been
     * projected.
     *
     * <p>The missing half of edge projection. An edge needs both endpoints, so
     * a relationship confirmed before its endpoint was projectable could not be
     * drawn when its own event was handled - and nothing ever came back for it,
     * because a published event is never reprocessed. This closes that: when a
     * node appears, the edges waiting on it are drawn.
     *
     * <p>Idempotent (MERGE on both sides) and bounded by the relationships that
     * actually name this object.
     */
    @Transactional
    public void redrawEdgesTouching(UUID canonicalObjectId) {
        if (!graph.isAvailable()) {
            return;
        }
        var waiting = new java.util.ArrayList<KnowledgeRelationship>();
        waiting.addAll(relationshipRepository.findByStateAndSourceObjectId(
                RelationshipState.CONFIRMED, canonicalObjectId));
        waiting.addAll(relationshipRepository.findByStateAndTargetObjectId(
                RelationshipState.CONFIRMED, canonicalObjectId));
        for (var relationship : waiting) {
            if (graph.mergeEdge(edgeOf(relationship))) {
                log.debug("Redrew edge {} now that {} is projected.",
                        relationship.getPublicId(), canonicalObjectId);
            }
        }
        // The derived edges that wait on an experience the same way: a
        // component's COMPOSES and an opportunity's RESTS_ON. Each derivation
        // is redrawn whole, from its own record.
        for (var componentId : compositionRepository.confirmedComponentsOf(canonicalObjectId)) {
            projectComponent(componentId);
        }
        experienceRepository.findById(canonicalObjectId).ifPresent(experience -> {
            for (var opportunityId : opportunityStore.qualifiedRestingOn(experience.getPublicId())) {
                projectOpportunity(opportunityId);
            }
        });
    }

    private static GraphEdge edgeOf(KnowledgeRelationship relationship) {
        return new GraphEdge(
                relationship.getRelationshipType(),
                relationship.getId(),
                relationship.getPublicId(),
                relationship.getSourceObjectType(),
                relationship.getSourceObjectId(),
                relationship.getTargetObjectType(),
                relationship.getTargetObjectId());
    }

    private void projectDomain(String domainCode) {
        // A domain has no canonical row, so its identity is derived from its
        // code. Deterministic, so the same domain is the same node on every
        // projection and after every rebuild.
        graph.mergeNode(new GraphNode(
                CanonicalObjectType.DOMAIN, DerivedNodeIds.forDomain(domainCode), domainCode, 0L,
                new LinkedHashMap<>(java.util.Map.of("code", domainCode))));
    }

    /**
     * Draws a persona from its code, as an experience names it (CC-2).
     *
     * <p>Resolves to the canonical row rather than deriving an id from the
     * code, which is what changed. Before CC-2 this hashed the string, so the
     * node carried a version of 0 and no properties beyond the code itself —
     * section 10.3 requires every node to retain canonicalObjectId and
     * canonicalVersion, and a derived Persona node could satisfy the letter of
     * that only because nothing else existed to point at.
     *
     * <p>An unresolvable code draws nothing. Confirmation refuses an experience
     * naming an unknown persona, so reaching this branch means a persona was
     * archived out from under a confirmed experience — worth a warning, and not
     * worth inventing a node the registry has never heard of.
     */
    private void projectPersonaByCode(String personaCode) {
        var confirmed = personaVersionRepository.findConfirmedByCodes(List.of(personaCode));
        if (confirmed.isEmpty()) {
            log.warn("Experience names persona '{}', which has no confirmed definition; "
                    + "no Persona node drawn.", personaCode);
            return;
        }
        projectPersonaVersion(confirmed.getFirst());
    }

    /** Redraws an outcome definition after its own confirmation (CC-3). */
    @Transactional
    public void projectOutcome(UUID outcomeId) {
        var confirmed = outcomeVersionRepository
                .findByOutcomeIdAndState(outcomeId, LifecycleState.CONFIRMED);
        if (confirmed.isEmpty()) {
            log.debug("Outcome {} has no confirmed version; nothing projected.", outcomeId);
            return;
        }
        graph.ensureSchema();
        var version = confirmed.get();
        var properties = new LinkedHashMap<String, Object>();
        properties.put("code", version.getOutcome().getCode());
        properties.put("name", version.getName());
        properties.put("unit", version.getUnit());
        properties.put("direction", version.getDirection().name());
        // The commitment, on the node. "Which outcomes are we missing across
        // the estate" is a graph question, and it cannot be asked of a node
        // that holds only a metric name.
        properties.put("target", version.getTargetValue() == null
                ? "" : version.getTargetValue().toPlainString());
        properties.put("contentHash", version.getContentHash());

        graph.mergeNode(new GraphNode(
                CanonicalObjectType.OUTCOME,
                version.getOutcome().getId(),
                version.getOutcome().getPublicId(),
                version.getVersion(),
                properties));
        recordState(version.getOutcome().getId(), version.getOutcome().getPublicId(),
                version.getVersion(), ProjectionStatus.PROJECTED);
    }

    /** Redraws a persona after its own confirmation (CC-2). */
    @Transactional
    public void projectPersona(UUID personaId) {
        var confirmed = personaVersionRepository
                .findByPersonaIdAndState(personaId, LifecycleState.CONFIRMED);
        if (confirmed.isEmpty()) {
            log.debug("Persona {} has no confirmed version; nothing projected.", personaId);
            return;
        }
        graph.ensureSchema();
        var version = projectPersonaVersion(confirmed.get());
        redrawExperiencesServing(version.getPersona().getCode());
        recordState(version.getPersona().getId(), version.getPersona().getPublicId(),
                version.getVersion(), ProjectionStatus.PROJECTED);
    }

    private PersonaVersion projectPersonaVersion(PersonaVersion version) {
        var properties = new LinkedHashMap<String, Object>();
        properties.put("code", version.getPersona().getCode());
        properties.put("name", version.getName());
        // The field that decides what a principle check concludes about every
        // experience serving this audience, so it belongs on the node rather
        // than only in Postgres.
        properties.put("actorType", version.getActorType().name());
        properties.put("classification", version.getClassification().name());
        properties.put("authorityLevel", version.getAuthorityLevel());
        properties.put("constraints", version.getConstraints());
        properties.put("preferredLanguages", version.getPreferredLanguages());
        properties.put("domainCodes", version.getDomainCodes());
        properties.put("contentHash", version.getContentHash());

        graph.mergeNode(new GraphNode(
                CanonicalObjectType.PERSONA,
                version.getPersona().getId(),
                version.getPersona().getPublicId(),
                version.getVersion(),
                properties));
        for (var domain : version.getDomainCodes()) {
            projectDomain(domain);
        }
        redraw(version.getPersona().getId(), inDomain(CanonicalObjectType.PERSONA, version.getPersona().getId(),
                version.getDomainCodes()));
        return version;
    }

    /** Redraws a confirmed persona's edges after its own confirmation, and each experience naming it. */
    private void redrawExperiencesServing(String personaCode) {
        redrawExperiencesNaming(v -> v.getPersonaCodes() != null && v.getPersonaCodes().contains(personaCode));
    }

    // ---- edges a record declares (7 November 2026) -----------------------------------------------------------

    /**
     * The edges an experience's confirmed version declares, each only where its other end resolves to a record the
     * graph draws: IN_DOMAIN each domain code; SERVES each confirmed persona; USES_PRINCIPLE each confirmed
     * principle. Capabilities are not drawn from the experience's own list: ASSEMBLED_FROM is what a confirmed
     * assembly's steps use (on production the list's names match no registered capability). The same list is what
     * {@link GraphRebuildService#checkConsistency} expects.
     */
    public List<DerivedEdge> declaredEdges(com.isc.edrak.experience.ExperienceVersion version) {
        var id = version.getExperience().getId();
        var edges = new java.util.ArrayList<>(inDomain(CanonicalObjectType.EXPERIENCE, id, version.getDomainCodes()));
        var personas = version.getPersonaCodes() == null || version.getPersonaCodes().isEmpty() ? List.<PersonaVersion>of()
                : personaVersionRepository.findConfirmedByCodes(version.getPersonaCodes());
        for (var persona : personas) {
            edges.add(new DerivedEdge(RelationshipType.SERVES, id, "persona:" + persona.getPersona().getCode(),
                    CanonicalObjectType.EXPERIENCE, id, CanonicalObjectType.PERSONA, persona.getPersona().getId(),
                    java.util.Map.of("declared", "personaCodes")));
        }
        for (var code : version.getPrincipleCodes() == null ? List.<String>of() : version.getPrincipleCodes()) {
            principleRepository.findByCode(code)
                    .filter(p -> constitutionVersionRepository.findByPrincipleIdAndState(p.getId(),
                            LifecycleState.CONFIRMED).isPresent())
                    .ifPresent(p -> edges.add(new DerivedEdge(RelationshipType.USES_PRINCIPLE, id,
                            "principle:" + code, CanonicalObjectType.EXPERIENCE, id,
                            CanonicalObjectType.CONSTITUTION_PRINCIPLE, p.getId(),
                            java.util.Map.of("declared", "principleCodes"))));
        }
        return edges;
    }

    /** IN_DOMAIN from a record to each distinct domain code it names. */
    public static List<DerivedEdge> inDomain(CanonicalObjectType type, UUID id, List<String> domainCodes) {
        if (domainCodes == null) {
            return List.of();
        }
        return domainCodes.stream().filter(c -> c != null && !c.isBlank()).distinct()
                .map(code -> new DerivedEdge(RelationshipType.IN_DOMAIN, id, "domain:" + code, type, id,
                        CanonicalObjectType.DOMAIN, DerivedNodeIds.forDomain(code), java.util.Map.of()))
                .toList();
    }

    /** Replaces the edges a record declared with the ones it declares now. */
    private void redraw(UUID derivedFrom, List<DerivedEdge> edges) {
        graph.deleteAssemblyEdges(derivedFrom);
        edges.forEach(graph::mergeDerivedEdge);
    }

    /** The declared edges of each confirmed experience the predicate picks, redrawn: their other end just appeared. */
    private void redrawExperiencesNaming(java.util.function.Predicate<com.isc.edrak.experience.ExperienceVersion> names) {
        for (var version : experienceVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            if (names.test(version)) {
                redraw(version.getExperience().getId(), declaredEdges(version));
            }
        }
    }

    /**
     * Redraws every edge confirmed experiences, knowledge and personas declare; idempotent. Run once a process is
     * ready, so a graph drawn before these edges existed (production, 7 November 2026) gains them without a rebuild.
     */
    @Transactional
    public int redrawDeclaredEdges() {
        var drawn = 0;
        for (var version : versionRepository.findByState(LifecycleState.CONFIRMED)) {
            var edges = inDomain(CanonicalObjectType.KNOWLEDGE, version.getEntry().getId(), version.getDomainCodes());
            version.getDomainCodes().forEach(this::projectDomain);
            redraw(version.getEntry().getId(), edges);
            drawn += edges.size();
        }
        for (var version : personaVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            var edges = inDomain(CanonicalObjectType.PERSONA, version.getPersona().getId(), version.getDomainCodes());
            version.getDomainCodes().forEach(this::projectDomain);
            redraw(version.getPersona().getId(), edges);
            drawn += edges.size();
        }
        for (var version : experienceVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            var edges = declaredEdges(version);
            version.getDomainCodes().forEach(this::projectDomain);
            redraw(version.getExperience().getId(), edges);
            drawn += edges.size();
        }
        return drawn;
    }

    /** ADR-106: the answered requests are read by SQL; field-injected so every constructor caller is unchanged. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.jdbc.core.JdbcTemplate revelationJdbc;

    /**
     * ADR-106: a pain an agent revealed when EdrakQi asked, drawn with what it rests on:
     * {@code PAIN -[:REVEALED_BY]-> EPISODE} (the failed run it was asked about) and
     * {@code PAIN -[:FELT_IN]-> EXPERIENCE}. Derived from the answered request; a request not answered draws nothing.
     * The shape, not the content: the pain node carries its area, state and classification, never its words.
     */
    @Transactional
    public void projectRevelation(UUID requestId) {
        if (revelationJdbc == null) {
            return;
        }
        var rows = revelationJdbc.queryForList("""
                select r.public_id, r.state, r.episode_id, r.experience_id, r.answered_pain_ref, r.answered_version,
                       p.id as pain_id, v.area_code, v.state as pain_state, v.classification
                from pain_revelation_request r
                left join pain p on p.public_id = r.answered_pain_ref
                left join pain_version v on v.pain_id = p.id and v.version = r.answered_version
                where r.id = ?""", requestId);
        graph.deleteAssemblyEdges(requestId);
        if (rows.isEmpty() || !"ANSWERED".equals(rows.getFirst().get("state"))
                || rows.getFirst().get("pain_id") == null) {
            recordState(requestId, rows.isEmpty() ? null : (String) rows.getFirst().get("public_id"), 0L,
                    ProjectionStatus.REMOVED);
            return;
        }
        var row = rows.getFirst();
        var ref = (String) row.get("public_id");
        var painId = (UUID) row.get("pain_id");
        graph.ensureSchema();
        var properties = new LinkedHashMap<String, Object>();
        properties.put("areaCode", String.valueOf(row.get("area_code")));
        properties.put("state", String.valueOf(row.get("pain_state")));
        properties.put("classification", String.valueOf(row.get("classification")));
        properties.put("origin", "AGENT_REPORT");
        graph.mergeNode(new GraphNode(CanonicalObjectType.PAIN, painId, (String) row.get("answered_pain_ref"),
                ((Number) row.get("answered_version")).longValue(), properties));
        // An ask about an experience held for having no pain (11 December 2026) has no failed run behind it.
        if (row.get("episode_id") != null) {
            graph.mergeDerivedEdge(new DerivedEdge(RelationshipType.REVEALED_BY, requestId, "revealed-by",
                    CanonicalObjectType.PAIN, painId, CanonicalObjectType.EPISODE, (UUID) row.get("episode_id"),
                    java.util.Map.of("request", ref)));
        }
        graph.mergeDerivedEdge(new DerivedEdge(RelationshipType.FELT_IN, requestId, "felt-in",
                CanonicalObjectType.PAIN, painId, CanonicalObjectType.EXPERIENCE, (UUID) row.get("experience_id"),
                java.util.Map.of("request", ref)));
        recordState(requestId, ref, 0L, ProjectionStatus.PROJECTED);
    }

    /** The answered requests, for a rebuild. */
    public List<UUID> answeredRevelations() {
        return revelationJdbc == null ? List.of() : revelationJdbc.queryForList(
                "select id from pain_revelation_request where state = 'ANSWERED'", UUID.class);
    }

    private void recordState(UUID objectId, String publicId, long version, ProjectionStatus status) {
        var now = clock.instant();
        projectionStateRepository
                .findByProjectionTargetAndCanonicalObjectId(ProjectionTarget.NEO4J, objectId)
                .ifPresentOrElse(
                        state -> state.update(version, state.getContentHash(), null, status, now),
                        () -> projectionStateRepository.save(new ProjectionState(
                                ProjectionTarget.NEO4J, objectId, publicId, version, "",
                                null, status, now)));
    }
}
