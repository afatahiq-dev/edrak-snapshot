package com.isc.edrak.common;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Component;

/**
 * Allocates public identifier numbers from PostgreSQL sequences created in
 * V001. Sequence allocation is deliberately outside the JPA identity model:
 * the UUID is the technical key, the public ID is the human-facing one.
 */
@Component
public class PublicIdSequence {

    private static final String KNOWLEDGE_SEQUENCE = "knowledge_public_id_seq";
    private static final String SOURCE_SEQUENCE = "source_public_id_seq";
    private static final String INGESTION_SEQUENCE = "ingestion_public_id_seq";
    private static final String PROPOSAL_SEQUENCE = "proposal_public_id_seq";
    private static final String CAPABILITY_SEQUENCE = "capability_public_id_seq";
    private static final String RELATIONSHIP_SEQUENCE = "relationship_public_id_seq";
    private static final String EXPERIENCE_SEQUENCE = "experience_public_id_seq";
    private static final String PATTERN_SEQUENCE = "pattern_public_id_seq";
    private static final String DECISION_SEQUENCE = "decision_public_id_seq";
    private static final String PRINCIPLE_SEQUENCE = "principle_public_id_seq";
    private static final String ASSEMBLY_SEQUENCE = "assembly_public_id_seq";
    private static final String CRITIQUE_SEQUENCE = "critique_public_id_seq";
    private static final String EPISODE_SEQUENCE = "episode_public_id_seq";
    private static final String LEARNING_SEQUENCE = "learning_public_id_seq";
    private static final String AUTHORITY_SEQUENCE = "authority_public_id_seq";
    private static final String PERSONA_SEQUENCE = "persona_public_id_seq";
    private static final String OUTCOME_SEQUENCE = "outcome_public_id_seq";
    private static final String OUTCOME_STATE_SEQUENCE = "outcome_state_public_id_seq";
    private static final String COMPATIBILITY_SEQUENCE = "compatibility_public_id_seq";
    private static final String SESSION_SEQUENCE = "session_public_id_seq";
    private static final String ACQUISITION_SEQUENCE = "acquisition_request_public_id_seq";
    private static final String PAIN_SEQUENCE = "pain_public_id_seq";
    private static final String PAIN_RELATIONSHIP_SEQUENCE = "pain_relationship_public_id_seq";
    private static final String ENRICHMENT_SEQUENCE = "enrichment_public_id_seq";
    private static final String OBJECTIVE_SEQUENCE = "objective_public_id_seq";
    private static final String COMPONENT_SEQUENCE = "component_public_id_seq";
    private static final String ASPECT_AUTHORITY_MAP_SEQUENCE = "aspect_authority_map_public_id_seq";
    private static final String TRANSACTION_PATTERN_SEQUENCE = "transaction_pattern_public_id_seq";
    private static final String SERVICE_SEQUENCE = "service_public_id_seq";
    private static final String SOLUTION_SEQUENCE = "solution_public_id_seq";
    private static final String SUGGESTION_SEQUENCE = "helix_suggestion_public_id_seq";

    @PersistenceContext
    private EntityManager entityManager;

    public String nextKnowledgePublicId() {
        return PublicIds.format(PublicIds.KNOWLEDGE_PREFIX, nextValue(KNOWLEDGE_SEQUENCE));
    }

    public String nextSourcePublicId() {
        return PublicIds.format(PublicIds.SOURCE_PREFIX, nextValue(SOURCE_SEQUENCE));
    }

    public String nextIngestionPublicId() {
        return PublicIds.format(PublicIds.INGESTION_PREFIX, nextValue(INGESTION_SEQUENCE));
    }

    public String nextProposalPublicId() {
        return PublicIds.format(PublicIds.PROPOSAL_PREFIX, nextValue(PROPOSAL_SEQUENCE));
    }

    public String nextCapabilityPublicId() {
        return PublicIds.format(PublicIds.CAPABILITY_PREFIX, nextValue(CAPABILITY_SEQUENCE));
    }

    public String nextRelationshipPublicId() {
        return PublicIds.format(PublicIds.RELATIONSHIP_PREFIX, nextValue(RELATIONSHIP_SEQUENCE));
    }

    public String nextExperiencePublicId() {
        return PublicIds.format(PublicIds.EXPERIENCE_PREFIX, nextValue(EXPERIENCE_SEQUENCE));
    }

    public String nextPatternPublicId() {
        return PublicIds.format(PublicIds.PATTERN_PREFIX, nextValue(PATTERN_SEQUENCE));
    }

    public String nextDecisionPublicId() {
        return PublicIds.format(PublicIds.DECISION_PREFIX, nextValue(DECISION_SEQUENCE));
    }

    public String nextPrinciplePublicId() {
        return PublicIds.format(PublicIds.PRINCIPLE_PREFIX, nextValue(PRINCIPLE_SEQUENCE));
    }

    public String nextAssemblyPublicId() {
        return PublicIds.format(PublicIds.ASSEMBLY_PREFIX, nextValue(ASSEMBLY_SEQUENCE));
    }

    public String nextCritiquePublicId() {
        return PublicIds.format(PublicIds.CRITIQUE_PREFIX, nextValue(CRITIQUE_SEQUENCE));
    }

    public String nextEpisodePublicId() {
        return PublicIds.format(PublicIds.EPISODE_PREFIX, nextValue(EPISODE_SEQUENCE));
    }

    public String nextLearningPublicId() {
        return PublicIds.format(PublicIds.LEARNING_PREFIX, nextValue(LEARNING_SEQUENCE));
    }

    public String nextAuthorityPublicId() {
        return PublicIds.format(PublicIds.AUTHORITY_PREFIX, nextValue(AUTHORITY_SEQUENCE));
    }

    public String nextPersonaPublicId() {
        return PublicIds.format(PublicIds.PERSONA_PREFIX, nextValue(PERSONA_SEQUENCE));
    }

    public String nextOutcomePublicId() {
        return PublicIds.format(PublicIds.OUTCOME_PREFIX, nextValue(OUTCOME_SEQUENCE));
    }

    public String nextOutcomeStatePublicId() {
        return PublicIds.format(PublicIds.OUTCOME_STATE_PREFIX, nextValue(OUTCOME_STATE_SEQUENCE));
    }

    public String nextCompatibilityPublicId() {
        return PublicIds.format(
                PublicIds.COMPATIBILITY_PREFIX, nextValue(COMPATIBILITY_SEQUENCE));
    }

    public String nextSessionPublicId() {
        return PublicIds.format(PublicIds.SESSION_PREFIX, nextValue(SESSION_SEQUENCE));
    }

    public String nextAcquisitionPublicId() {
        return PublicIds.format(PublicIds.ACQUISITION_PREFIX, nextValue(ACQUISITION_SEQUENCE));
    }

    /** V070. */
    public String nextPainPublicId() {
        return PublicIds.format(PublicIds.PAIN_PREFIX, nextValue(PAIN_SEQUENCE));
    }

    /** V070. */
    public String nextPainRelationshipPublicId() {
        return PublicIds.format(
                PublicIds.PAIN_RELATIONSHIP_PREFIX, nextValue(PAIN_RELATIONSHIP_SEQUENCE));
    }

    /** V071. */
    public String nextEnrichmentPublicId() {
        return PublicIds.format(PublicIds.ENRICHMENT_PREFIX, nextValue(ENRICHMENT_SEQUENCE));
    }

    /** V074. */
    public String nextObjectivePublicId() {
        return PublicIds.format(PublicIds.OBJECTIVE_PREFIX, nextValue(OBJECTIVE_SEQUENCE));
    }

    /** V079. */
    public String nextComponentPublicId() {
        return PublicIds.format(PublicIds.COMPONENT_PREFIX, nextValue(COMPONENT_SEQUENCE));
    }

    public String nextAspectAuthorityMapPublicId() {
        return PublicIds.format(PublicIds.ASPECT_AUTHORITY_MAP_PREFIX, nextValue(ASPECT_AUTHORITY_MAP_SEQUENCE));
    }

    /** V089. */
    public String nextTransactionPatternPublicId() {
        return PublicIds.format(PublicIds.TRANSACTION_PATTERN_PREFIX, nextValue(TRANSACTION_PATTERN_SEQUENCE));
    }

    /** V089. */
    public String nextServicePublicId() {
        return PublicIds.format(PublicIds.SERVICE_PREFIX, nextValue(SERVICE_SEQUENCE));
    }

    /** V096. */
    public String nextSolutionPublicId() {
        return PublicIds.format(PublicIds.SOLUTION_PREFIX, nextValue(SOLUTION_SEQUENCE));
    }

    /** V099. */
    public String nextSuggestionPublicId() {
        return PublicIds.format(PublicIds.SUGGESTION_PREFIX, nextValue(SUGGESTION_SEQUENCE));
    }

    /**
     * The sequence name is a compile-time constant, never caller input:
     * {@code nextval()} takes a regclass, which cannot be supplied as a bind
     * parameter without an explicit cast.
     */
    private long nextValue(String sequenceName) {
        var result = entityManager
                .createNativeQuery("SELECT nextval('" + sequenceName + "')")
                .getSingleResult();
        return ((Number) result).longValue();
    }
}
