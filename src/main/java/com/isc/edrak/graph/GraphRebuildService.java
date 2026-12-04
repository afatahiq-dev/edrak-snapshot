package com.isc.edrak.graph;

import com.isc.edrak.assembly.AssemblyVersionRepository;
import com.isc.edrak.episode.EpisodeRepository;
import com.isc.edrak.learning.LearningVersionRepository;
import com.isc.edrak.capabilitycontext.CapabilityReferenceRepository;
import com.isc.edrak.constitution.ConstitutionVersionRepository;
import com.isc.edrak.decision.DecisionRecordRepository;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.outbox.ProjectionStateRepository;
import com.isc.edrak.outbox.ProjectionTarget;
import com.isc.edrak.pattern.ExperiencePatternVersionRepository;
import com.isc.edrak.outcome.OutcomeDefinitionVersionRepository;
import com.isc.edrak.persona.PersonaVersionRepository;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;

/**
 * Rebuilds the cognitive graph from PostgreSQL (specification sections 10.3 and
 * 20.1: "Deleting Neo4j and rebuilding from PostgreSQL must recover graph
 * relationships").
 *
 * <p>Nodes before edges, necessarily: an edge is drawn by matching its
 * endpoints, and an endpoint that has not been projected yet cannot be matched.
 * The projector refuses to create a placeholder node for a missing endpoint
 * rather than inventing one with no canonical identity, so ordering here is
 * what makes a rebuild complete rather than partial.
 */
@Service
public class GraphRebuildService {

    private static final Logger log = LoggerFactory.getLogger(GraphRebuildService.class);

    static final String ACTION_REBUILD = "GRAPH_REBUILD";
    static final String OBJECT_PROJECTION = "PROJECTION";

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
    private final GraphProjector projector;
    private final CognitiveGraph graph;
    private final OutboxRecorder outboxRecorder;
    private final AuditService auditService;
    private final java.time.Clock clock;
    private final com.isc.edrak.component.ComponentVersionRepository componentVersionRepository;
    private final com.isc.edrak.component.ComponentCompositionRepository compositionRepository;
    private final com.isc.edrak.opportunity.OpportunityStore opportunityStore;
    private final com.isc.edrak.experience.ExperienceRepository experienceRepository;

    public GraphRebuildService(KnowledgeVersionRepository versionRepository,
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
                               GraphProjector projector,
                               CognitiveGraph graph,
                               OutboxRecorder outboxRecorder,
                               AuditService auditService,
                               java.time.Clock clock,
                               com.isc.edrak.component.ComponentVersionRepository componentVersionRepository,
                               com.isc.edrak.component.ComponentCompositionRepository compositionRepository,
                               com.isc.edrak.opportunity.OpportunityStore opportunityStore,
                               com.isc.edrak.experience.ExperienceRepository experienceRepository) {
        this.componentVersionRepository = componentVersionRepository;
        this.compositionRepository = compositionRepository;
        this.opportunityStore = opportunityStore;
        this.experienceRepository = experienceRepository;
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
        this.projector = projector;
        this.graph = graph;
        this.outboxRecorder = outboxRecorder;
        this.auditService = auditService;
        this.clock = clock;
    }

    @Transactional
    public GraphRebuildReport rebuild(CallerIdentity caller) {
        requireAdminAuthority(caller);
        var startedAt = clock.instant();

        graph.clear();
        projectionStateRepository.deleteByProjectionTarget(ProjectionTarget.NEO4J);
        graph.ensureSchema();

        var knowledge = 0;
        for (var version : versionRepository.findByState(LifecycleState.CONFIRMED)) {
            projector.projectKnowledge(version.getEntry().getId());
            knowledge++;
        }
        var capabilities = 0;
        for (var capability : capabilityRepository.findAll()) {
            projector.projectCapability(capability.getId());
            capabilities++;
        }
        // Before experiences, so a Persona node is drawn from its canonical
        // row rather than by the first experience that happens to name it.
        // Same node either way, and this way the rebuild does not depend on
        // whether anybody serves the audience yet.
        var personas = 0;
        for (var version : personaVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            projector.projectPersona(version.getPersona().getId());
            personas++;
        }
        // Before episodes, for the same reason personas come before
        // experiences: an Outcome node is a definition the enterprise
        // confirmed, not a by-product of something having measured it.
        var outcomes = 0;
        for (var version : outcomeVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            projector.projectOutcome(version.getOutcome().getId());
            outcomes++;
        }
        // Principles before experiences: an experience's USES_PRINCIPLE edges need their principle drawn.
        var principles = 0;
        for (var version : constitutionVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            projector.projectPrinciple(version.getPrinciple().getId());
            principles++;
        }
        var experiences = 0;
        for (var version : experienceVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            projector.projectExperience(version.getExperience().getId());
            experiences++;
        }
        var patterns = 0;
        for (var version : patternVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            projector.projectPattern(version.getPattern().getId());
            patterns++;
        }
        var decisions = 0;
        for (var decision : decisionRepository.findByState(LifecycleState.CONFIRMED)) {
            projector.projectDecision(decision.getId());
            decisions++;
        }
        var episodes = 0;
        for (var episode : episodeRepository.findAll()) {
            projector.projectEpisode(episode.getId());
            episodes++;
        }
        // ADR-106: revealed pains and what they rest on; their episodes and experiences are drawn above.
        for (var request : projector.answeredRevelations()) {
            projector.projectRevelation(request);
        }
        var learnings = 0;
        for (var version : learningVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            projector.projectLearning(version.getLearning().getId());
            learnings++;
        }
        // Edges last: both endpoints must already be nodes.
        var assemblies = 0;
        for (var version : assemblyVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            projector.projectAssembly(version.getAssembly().getId());
            assemblies++;
        }
        // Components and opportunities draw derived edges to experiences
        // (ADR-059), so they come after the experiences are nodes.
        var components = 0;
        for (var version : componentVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            projector.projectComponent(version.getComponent().getId());
            components++;
        }
        var opportunities = 0;
        for (var opportunityId : opportunityStore.qualified()) {
            projector.projectOpportunity(opportunityId);
            opportunities++;
        }
        var relationships = 0;
        for (var relationship : relationshipRepository.findByState(RelationshipState.CONFIRMED)) {
            projector.projectRelationship(relationship.getId());
            relationships++;
        }

        var report = new GraphRebuildReport(knowledge, capabilities, personas, outcomes,
                experiences, patterns, principles, decisions, episodes, learnings,
                assemblies, components, opportunities, relationships,
                graph.countNodes(), graph.countRelationships(),
                java.time.Duration.between(startedAt, clock.instant()).toMillis());

        outboxRecorder.recordStandalone(EventType.PROJECTION_REBUILD_REQUESTED,
                OutboxRecorder.AGGREGATE_PROJECTION, UUID.randomUUID(),
                Map.of("target", ProjectionTarget.NEO4J.name(), "relationships", relationships));
        // A LinkedHashMap rather than Map.of: there are more than ten counts
        // now, and the audit detail should read in the order things were
        // projected rather than in hash order.
        var detail = new java.util.LinkedHashMap<String, Object>();
        detail.put("target", ProjectionTarget.NEO4J.name());
        detail.put("knowledge", knowledge);
        detail.put("capabilities", capabilities);
        detail.put("personas", personas);
        detail.put("outcomes", outcomes);
        detail.put("experiences", experiences);
        detail.put("patterns", patterns);
        detail.put("principles", principles);
        detail.put("decisions", decisions);
        detail.put("episodes", episodes);
        detail.put("learnings", learnings);
        detail.put("assemblies", assemblies);
        detail.put("components", components);
        detail.put("opportunities", opportunities);
        detail.put("relationships", relationships);
        auditService.recordAllowed(caller, ACTION_REBUILD, OBJECT_PROJECTION, null, null, null,
                detail);
        log.info("Rebuilt the cognitive graph: {} knowledge, {} capabilities, {} experiences, "
                        + "{} patterns, {} principles, {} decisions, {} episodes, "
                        + "{} learnings, {} assemblies, {} relationships.",
                knowledge, capabilities, experiences, patterns, principles, decisions,
                episodes, learnings, assemblies, relationships);
        return report;
    }

    /** Compares the graph against canonical state without changing either. */
    @Transactional(readOnly = true)
    public GraphConsistencyReport checkConsistency() {
        var available = graph.isAvailable();
        var expectedNodes = versionRepository.findByState(LifecycleState.CONFIRMED).size()
                + (int) capabilityRepository.count()
                + personaVersionRepository.findByState(LifecycleState.CONFIRMED).size()
                + outcomeVersionRepository.findByState(LifecycleState.CONFIRMED).size()
                + experienceVersionRepository.findByState(LifecycleState.CONFIRMED).size()
                + patternVersionRepository.findByState(LifecycleState.CONFIRMED).size()
                + constitutionVersionRepository.findByState(LifecycleState.CONFIRMED).size()
                + decisionRepository.findByState(LifecycleState.CONFIRMED).size()
                + (int) episodeRepository.count()
                + learningVersionRepository.findByState(LifecycleState.CONFIRMED).size()
                + componentVersionRepository.findByState(LifecycleState.CONFIRMED).size()
                + opportunityStore.qualified().size();
        // Asserted relationships plus the edges confirmed assemblies derive.
        // Counting only the asserted ones would report every assembly in the
        // repository as an inconsistency.
        //
        // Only relationships whose endpoints are actually projected count as
        // owed. A confirmed relationship pointing at something the graph does
        // not hold — a persona nobody serves, an object with no confirmed
        // version — can never be drawn, and counting it as missing would show
        // an operator drift that no rebuild clears. Those are reported
        // separately as dangling.
        var confirmed = relationshipRepository.findByState(RelationshipState.CONFIRMED);
        var endpoints = new java.util.HashSet<UUID>();
        confirmed.forEach(relationship -> {
            endpoints.add(relationship.getSourceObjectId());
            endpoints.add(relationship.getTargetObjectId());
        });
        var present = available ? graph.presentNodes(endpoints) : java.util.Set.<UUID>of();
        var drawable = available
                ? (int) confirmed.stream()
                        .filter(relationship -> present.contains(relationship.getSourceObjectId())
                                && present.contains(relationship.getTargetObjectId()))
                        .count()
                : confirmed.size();
        var dangling = confirmed.size() - drawable;

        var expectedEdges = drawable + expectedDerivedEdges();
        return new GraphConsistencyReport(
                available,
                expectedNodes,
                expectedEdges,
                dangling,
                available ? graph.countNodes() : 0L,
                available ? graph.countRelationships() : 0L);
    }

    /**
     * How many edges the confirmed assemblies should have drawn.
     *
     * <p>Counted the way the projector draws them rather than from a stored
     * number: a count that could drift from the projector would make the
     * consistency check attest to its own bookkeeping instead of to the graph.
     *
     * <p>A step with an unresolved capability contributes nothing, and neither
     * does a dependency with an unresolved end — there is no node to point at.
     */
    private int expectedDerivedEdges() {
        var expected = 0;

        // The edges confirmed experiences, knowledge and personas declare (7 November 2026), as the projector draws
        // them: each only where its other end resolves.
        for (var version : experienceVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            expected += projector.declaredEdges(version).size();
        }
        for (var version : versionRepository.findByState(LifecycleState.CONFIRMED)) {
            expected += GraphProjector.inDomain(CanonicalObjectType.KNOWLEDGE, version.getEntry().getId(),
                    version.getDomainCodes()).size();
        }
        for (var version : personaVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            expected += GraphProjector.inDomain(CanonicalObjectType.PERSONA, version.getPersona().getId(),
                    version.getDomainCodes()).size();
        }

        var projectedExperienceIds = experienceVersionRepository
                .findByState(LifecycleState.CONFIRMED).stream()
                .map(version -> version.getExperience().getId())
                .collect(java.util.stream.Collectors.toSet());
        // A confirmed component draws PART_OF its domain, and COMPOSES each
        // experience a person confirmed it holds that is itself in the graph.
        for (var version : componentVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            expected++;
            for (var edge : compositionRepository.findByComponent(version.getComponent().getId())) {
                if (edge.getState() == com.isc.edrak.component.ComponentCompositionState.CONFIRMED
                        && projectedExperienceIds.contains(edge.getExperience().getId())) {
                    expected++;
                }
            }
        }
        // A qualified opportunity draws RESTS_ON each experience it rests on that is in the graph.
        for (var opportunityId : opportunityStore.qualified()) {
            var row = opportunityStore.findById(opportunityId).orElse(null);
            if (row == null) {
                continue;
            }
            for (var experienceRef : row.experiences()) {
                if (experienceRepository.findByPublicId(experienceRef)
                        .filter(e -> projectedExperienceIds.contains(e.getId())).isPresent()) {
                    expected++;
                }
            }
        }

        // Each episode draws HAS_EPISODE, plus one PRODUCES per metric it
        // measured (section 10.2) — but only when its experience is actually in
        // the graph to draw from.
        //
        // Both edges originate at the EXPERIENCE node, which exists only once
        // the experience has a confirmed version. An episode recorded against an
        // experience still in PROPOSED has a node and can have no edges, so
        // counting it here reported drift that no rebuild could ever clear. That
        // is exactly the reasoning applied to asserted relationships below, and
        // it was simply never applied here: the campaign recorded episodes
        // against an experience whose confirmation had failed, and graph
        // consistency stayed red afterwards no matter how often it was rebuilt.
        var projectedExperiences = experienceVersionRepository
                .findByState(LifecycleState.CONFIRMED).stream()
                .map(version -> version.getExperience().getId())
                .collect(java.util.stream.Collectors.toSet());
        for (var episode : episodeRepository.findAll()) {
            if (!projectedExperiences.contains(episode.getExperienceId())) {
                continue;
            }
            expected += 1 + episode.getMeasurements().size();
        }
        // Each confirmed learning draws SUPPORTS from every episode it cites.
        for (var version : learningVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            expected += version.getEvidence().size();
        }

        // ASSEMBLED_FROM starts at the EXPERIENCE node too, so it is owed only
        // while the experience has a confirmed version - the same reasoning as
        // episodes above. An experience archived after its assembly was
        // confirmed keeps that assembly CONFIRMED and has no node to draw from;
        // counting its steps reported drift no rebuild could clear. REQUIRES
        // runs capability to capability and is owed either way.
        for (var version : assemblyVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            var experienceInGraph = projectedExperiences.contains(version.getAssembly().getExperienceId());
            var resolved = new java.util.HashMap<String, UUID>();
            for (var node : version.getNodes()) {
                if (node.getCapabilityId() != null) {
                    resolved.put(node.getNodeKey(), node.getCapabilityId());
                    if (experienceInGraph) {
                        expected++;
                    }
                }
            }
            for (var edge : version.getEdges()) {
                var from = resolved.get(edge.getFromNodeKey());
                var to = resolved.get(edge.getToNodeKey());
                if (from != null && to != null && !from.equals(to)) {
                    expected++;
                }
            }
        }
        return expected;
    }

    private void requireAdminAuthority(CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            auditService.recordDenied(caller, ACTION_REBUILD, OBJECT_PROJECTION, null, null, null,
                    Map.of("reason", "rebuild requires validation authority"));
            throw new NotAuthorizedException(
                    "Rebuilding a projection requires validation authority.");
        }
    }

    /**
     * @param nodesInGraph includes domain nodes, which have no canonical row of
     *                     their own and so are not counted as expected
     */
    public record GraphRebuildReport(int knowledgeProjected, int capabilitiesProjected,
                                     int personasProjected, int outcomesProjected,
                                     int experiencesProjected, int patternsProjected,
                                     int principlesProjected, int decisionsProjected,
                                     int episodesProjected, int learningsProjected,
                                     int assembliesProjected, int componentsProjected,
                                     int opportunitiesProjected,
                                     int relationshipsProjected, long nodesInGraph,
                                     long relationshipsInGraph, long durationMillis) {
    }

    /**
     * @param danglingRelationships confirmed relationships that cannot be drawn
     *                              because an endpoint is not in the graph.
     *                              Reported rather than counted as missing: a
     *                              rebuild will never fix one, so folding it
     *                              into drift gives an operator a number that
     *                              stays red forever and teaches them to ignore
     *                              the metric.
     */
    public record GraphConsistencyReport(boolean graphAvailable, int expectedNodes,
                                         int expectedRelationships, int danglingRelationships,
                                         long nodesInGraph, long relationshipsInGraph) {

        /**
         * Edges are the check that matters, and the count covers both kinds:
         * relationships someone asserted and edges a confirmed assembly
         * derives. Node counts include Domain nodes that no canonical row
         * produces, so an exact node match is not the property to assert.
         * Persona left that list in CC-2 and Outcome in CC-3, when each gained
         * a table.
         */
        public boolean isConsistent() {
            return graphAvailable && relationshipsInGraph == expectedRelationships
                    && nodesInGraph >= expectedNodes;
        }
    }
}
