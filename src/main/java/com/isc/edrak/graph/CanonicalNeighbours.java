package com.isc.edrak.graph;

import com.isc.edrak.capabilitycontext.CapabilityReferenceRepository;
import com.isc.edrak.constitution.ConstitutionVersionRepository;
import com.isc.edrak.decision.DecisionRecordRepository;
import com.isc.edrak.domain.KnowledgeDomainRepository;
import com.isc.edrak.domain.KnowledgeDomainVersionRepository;
import com.isc.edrak.episode.EpisodeRepository;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.learning.LearningVersionRepository;
import com.isc.edrak.outcome.OutcomeDefinitionVersionRepository;
import com.isc.edrak.pattern.ExperiencePatternVersionRepository;
import com.isc.edrak.persona.PersonaVersionRepository;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Asks PostgreSQL about a graph neighbour that is neither knowledge nor
 * experience: does it still exist, is it still confirmed, and may this caller
 * read it.
 *
 * <p>Every one of these node types carries a classification in the canonical
 * record, and naming a restricted episode or decision tells a caller that it
 * exists and what it is attached to, even with no title beside it. The graph
 * cannot answer that question: it is a projection, stale by exactly the
 * projection lag, and a node is not a promise that the row behind it is still
 * there. So the identifier returned is the one PostgreSQL holds, and anything
 * PostgreSQL cannot find or no longer confirms is treated as absent.
 *
 * <p>Mirrors what {@link GraphProjector} draws: only confirmed versions become
 * nodes, so only a confirmed version is accepted here.
 */
@Component
class CanonicalNeighbours {

    private final CapabilityReferenceRepository capabilities;
    private final KnowledgeDomainRepository domains;
    private final KnowledgeDomainVersionRepository domainVersions;
    private final ExperiencePatternVersionRepository patternVersions;
    private final PersonaVersionRepository personaVersions;
    private final DecisionRecordRepository decisions;
    private final ConstitutionVersionRepository principleVersions;
    private final EpisodeRepository episodes;
    private final LearningVersionRepository learningVersions;
    private final OutcomeDefinitionVersionRepository outcomeVersions;
    private final com.isc.edrak.component.ComponentVersionRepository componentVersions;
    private final com.isc.edrak.opportunity.OpportunityStore opportunities;

    CanonicalNeighbours(CapabilityReferenceRepository capabilities,
                        KnowledgeDomainRepository domains,
                        KnowledgeDomainVersionRepository domainVersions,
                        ExperiencePatternVersionRepository patternVersions,
                        PersonaVersionRepository personaVersions,
                        DecisionRecordRepository decisions,
                        ConstitutionVersionRepository principleVersions,
                        EpisodeRepository episodes,
                        LearningVersionRepository learningVersions,
                        OutcomeDefinitionVersionRepository outcomeVersions,
                        com.isc.edrak.component.ComponentVersionRepository componentVersions,
                        com.isc.edrak.opportunity.OpportunityStore opportunities) {
        this.componentVersions = componentVersions;
        this.opportunities = opportunities;
        this.capabilities = capabilities;
        this.domains = domains;
        this.domainVersions = domainVersions;
        this.patternVersions = patternVersions;
        this.personaVersions = personaVersions;
        this.decisions = decisions;
        this.principleVersions = principleVersions;
        this.episodes = episodes;
        this.learningVersions = learningVersions;
        this.outcomeVersions = outcomeVersions;
    }

    /**
     * The neighbour's public identifier as the canonical record states it, if
     * the record still confirms it and the caller may read it.
     */
    Optional<String> readablePublicId(CognitiveGraph.GraphNeighbour neighbour,
                                      CallerIdentity caller) {
        var id = neighbour.canonicalObjectId();
        return switch (neighbour.type().resolvesAs()) {
            case CAPABILITY -> capabilities.findById(id)
                    .filter(capability -> caller.mayRead(capability.getClassification()))
                    .map(capability -> capability.getPublicId());
            case DOMAIN -> readableDomain(neighbour, caller);
            case EXPERIENCE_PATTERN -> patternVersions
                    .findByPatternIdAndState(id, LifecycleState.CONFIRMED)
                    .filter(version -> caller.mayRead(version.getClassification()))
                    .map(version -> version.getPattern().getPublicId());
            case PERSONA -> personaVersions
                    .findByPersonaIdAndState(id, LifecycleState.CONFIRMED)
                    .filter(version -> caller.mayRead(version.getClassification()))
                    .map(version -> version.getPersona().getPublicId());
            case DECISION -> decisions.findById(id)
                    .filter(decision -> decision.getState() == LifecycleState.CONFIRMED)
                    .filter(decision -> caller.mayRead(decision.getClassification()))
                    .map(decision -> decision.getPublicId());
            case CONSTITUTION_PRINCIPLE -> principleVersions
                    .findByPrincipleIdAndState(id, LifecycleState.CONFIRMED)
                    .filter(version -> caller.mayRead(version.getClassification()))
                    .map(version -> version.getPrinciple().getPublicId());
            // An episode records what happened rather than proposing anything,
            // so there is no lifecycle to check; its classification still holds.
            case EPISODE -> episodes.findById(id)
                    .filter(episode -> caller.mayRead(episode.getClassification()))
                    .map(episode -> episode.getPublicId());
            case LEARNING -> learningVersions
                    .findByLearningIdAndState(id, LifecycleState.CONFIRMED)
                    .filter(version -> caller.mayRead(version.getClassification()))
                    .map(version -> version.getLearning().getPublicId());
            case OUTCOME -> outcomeVersions
                    .findByOutcomeIdAndState(id, LifecycleState.CONFIRMED)
                    .filter(version -> caller.mayRead(version.getClassification()))
                    .map(version -> version.getOutcome().getPublicId());
            // ADR-059: a component is drawn from its confirmed wording, and
            // carries that wording's classification.
            case COMPONENT -> componentVersions
                    .findByComponentIdAndState(id, LifecycleState.CONFIRMED)
                    .filter(version -> caller.mayRead(version.getClassification()))
                    .map(version -> version.getComponent().getPublicId());
            // An opportunity carries the experts' words, which the register
            // reads at INTERNAL; only a qualified one is drawn.
            case OPPORTUNITY -> opportunities.confirmedVersion(id)
                    .filter(version -> caller.mayRead(com.isc.edrak.common.Classification.INTERNAL))
                    .flatMap(version -> opportunities.findById(id))
                    .map(com.isc.edrak.opportunity.OpportunityStore.Row::publicId);
            // Knowledge and experience carry titles and are resolved where the
            // title is read. A label nobody has taught this switch about is not
            // named: failing closed is the only safe default for a new type.
            default -> Optional.empty();
        };
    }

    /**
     * A domain has no row keyed by its node id, only an id derived from its
     * code. So the code on the node must derive the node's own id — otherwise
     * the node is not the domain it claims to be — and the registry's confirmed
     * definition, which carries a classification since domains became
     * governed, decides the rest.
     */
    private Optional<String> readableDomain(CognitiveGraph.GraphNeighbour neighbour,
                                            CallerIdentity caller) {
        var code = neighbour.canonicalPublicId();
        if (code == null
                || !DerivedNodeIds.forDomain(code).equals(neighbour.canonicalObjectId())) {
            return Optional.empty();
        }
        return domains.findByCode(code)
                .flatMap(domain -> domainVersions
                        .findByDomainIdAndState(domain.getId(), LifecycleState.CONFIRMED))
                .filter(version -> caller.mayRead(version.getClassification()))
                .map(version -> code);
    }
}
