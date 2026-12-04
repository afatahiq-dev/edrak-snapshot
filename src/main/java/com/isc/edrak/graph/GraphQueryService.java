package com.isc.edrak.graph;

import com.isc.edrak.capabilitycontext.CapabilityReferenceService;
import com.isc.edrak.knowledge.KnowledgeEntryRepository;
import com.isc.edrak.knowledge.KnowledgeNotFoundException;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Relationship questions (specification section 10).
 *
 * <p>The questions the M6 definition of done names: "what policy governs this
 * capability?" and "what is connected to this?". Neo4j finds the neighbours;
 * PostgreSQL says what they are and whether the caller may see them. The graph
 * is never the last word on either, for the same reason the semantic index is
 * not (section 9.4): it is a projection, and it can be stale by exactly the
 * projection lag.
 */
@Service
public class GraphQueryService {

    private final CognitiveGraph graph;
    private final GraphProperties properties;
    private final KnowledgeEntryRepository entryRepository;
    private final KnowledgeVersionRepository versionRepository;
    private final com.isc.edrak.experience.ExperienceRepository experienceRepository;
    private final com.isc.edrak.experience.ExperienceVersionRepository experienceVersionRepository;
    private final CapabilityReferenceService capabilityService;
    private final CanonicalNeighbours canonicalNeighbours;

    public GraphQueryService(CognitiveGraph graph,
                             GraphProperties properties,
                             KnowledgeEntryRepository entryRepository,
                             KnowledgeVersionRepository versionRepository,
                             com.isc.edrak.experience.ExperienceRepository experienceRepository,
                             com.isc.edrak.experience.ExperienceVersionRepository
                                     experienceVersionRepository,
                             CapabilityReferenceService capabilityService,
                             CanonicalNeighbours canonicalNeighbours) {
        this.canonicalNeighbours = canonicalNeighbours;
        this.graph = graph;
        this.properties = properties;
        this.entryRepository = entryRepository;
        this.versionRepository = versionRepository;
        this.experienceRepository = experienceRepository;
        this.experienceVersionRepository = experienceVersionRepository;
        this.capabilityService = capabilityService;
    }

    /**
     * What governs a capability.
     *
     * <p>Section 10.2 writes this as {@code POLICY -[:GOVERNS]-> CAPABILITY};
     * until the Policy aggregate arrives at M7 the governing object is the
     * confirmed knowledge that states the policy, which is where the enterprise
     * actually wrote it down.
     */
    @Transactional(readOnly = true)
    public List<GovernedByResult> whatGoverns(String capabilityRef, CallerIdentity caller) {
        var capability = capabilityService.require(capabilityRef);
        var results = new ArrayList<GovernedByResult>();

        for (var neighbour : graph.neighbours(capability.getId(),
                List.of(RelationshipType.GOVERNS), properties.expansionLimit())) {
            if (neighbour.type() != CanonicalObjectType.KNOWLEDGE) {
                continue;
            }
            resolveReadable(neighbour.canonicalObjectId(), caller)
                    .ifPresent(version -> results.add(new GovernedByResult(
                            version.getEntry().getPublicId(),
                            version.getVersion(),
                            version.getTitle(),
                            version.getState().name(),
                            version.getAuthorityLevel(),
                            version.getClassification().name(),
                            capability.getPublicId(),
                            capability.getRegistryId())));
        }
        return results;
    }

    /**
     * Everything connected to a canonical object, one hop out.
     *
     * <p>Accepts a knowledge or an experience identifier. From M7 the more
     * interesting question is usually about an experience — what it is
     * assembled from, who it serves, which principles it answers to — and an
     * endpoint that only understood knowledge would leave that unanswerable
     * over the graph that exists to answer it.
     */
    @Transactional(readOnly = true)
    public List<NeighbourResult> connectedTo(String publicId, CallerIdentity caller) {
        var seedId = entryRepository.findByPublicId(publicId)
                .map(com.isc.edrak.knowledge.KnowledgeEntry::getId)
                .or(() -> experienceRepository.findByPublicId(publicId)
                        .or(() -> experienceRepository.findByCode(publicId))
                        .map(com.isc.edrak.experience.Experience::getId))
                .orElseThrow(() -> new KnowledgeNotFoundException(publicId));
        // The object asked about is read through the same gate as its
        // neighbours. Listing the readable neighbours of an object the caller
        // may not see says the object exists and what it touches; so it
        // answers as an object that does not exist.
        if (resolveReadable(seedId, caller).isEmpty() && resolveReadableExperience(seedId, caller).isEmpty()) {
            throw new KnowledgeNotFoundException(publicId);
        }

        var results = new ArrayList<NeighbourResult>();
        // One entry per distinct neighbour and relationship, not per edge. The
        // same pair can be connected twice for different reasons — somebody
        // asserted the relationship and a confirmed assembly also implies it —
        // and since a result carries no provenance, the repeat tells a caller
        // nothing and reads as two capabilities where there is one.
        var seen = new java.util.HashSet<String>();
        for (var neighbour : graph.neighbours(seedId, List.of(),
                properties.expansionLimit())) {
            if (!seen.add("%s|%s|%s".formatted(neighbour.canonicalObjectId(),
                    neighbour.via(), neighbour.direction()))) {
                continue;
            }
            if (neighbour.type() == CanonicalObjectType.KNOWLEDGE) {
                resolveReadable(neighbour.canonicalObjectId(), caller)
                        .ifPresent(version -> results.add(new NeighbourResult(
                                neighbour.type().name(),
                                version.getEntry().getPublicId(),
                                version.getTitle(),
                                neighbour.via().name(),
                                neighbour.direction())));
            } else if (neighbour.type() == CanonicalObjectType.EXPERIENCE) {
                resolveReadableExperience(neighbour.canonicalObjectId(), caller)
                        .ifPresent(version -> results.add(new NeighbourResult(
                                neighbour.type().name(),
                                version.getExperience().getPublicId(),
                                version.getName(),
                                neighbour.via().name(),
                                neighbour.direction())));
            } else {
                // No title for these, only the identifier — but even the
                // identifier is the canonical record's to give. This used to
                // name whatever the node said, on the reasoning that these
                // types carry no classified content; every one of them has a
                // classification in PostgreSQL, and a stale node would name
                // an object that has since been withdrawn.
                canonicalNeighbours.readablePublicId(neighbour, caller)
                        .ifPresent(canonicalPublicId -> results.add(new NeighbourResult(
                                neighbour.type().name(),
                                canonicalPublicId,
                                null,
                                neighbour.via().name(),
                                neighbour.direction())));
            }
        }
        return results;
    }

    /**
     * A graph neighbour is a candidate, not a result. The canonical record
     * decides whether it is still confirmed and whether this caller may read it.
     */
    private java.util.Optional<com.isc.edrak.knowledge.KnowledgeVersion> resolveReadable(
            UUID entryId, CallerIdentity caller) {
        return versionRepository.findByEntryIdAndState(entryId, LifecycleState.CONFIRMED)
                .filter(version -> caller.mayRead(version.getClassification()));
    }

    private java.util.Optional<com.isc.edrak.experience.ExperienceVersion> resolveReadableExperience(
            UUID experienceId, CallerIdentity caller) {
        return experienceVersionRepository
                .findByExperienceIdAndState(experienceId, LifecycleState.CONFIRMED)
                .filter(version -> caller.mayRead(version.getClassification()));
    }

    public record GovernedByResult(String canonicalPublicId, long version, String title,
                                   String state, int authorityLevel, String classification,
                                   String capabilityPublicId, String capabilityRegistryId) {
    }

    public record NeighbourResult(String objectType, String canonicalPublicId, String title,
                                  String via, String direction) {
    }
}
