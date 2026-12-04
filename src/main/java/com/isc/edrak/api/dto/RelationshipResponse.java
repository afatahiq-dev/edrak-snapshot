package com.isc.edrak.api.dto;

import com.isc.edrak.graph.CanonicalObjectType;
import com.isc.edrak.graph.KnowledgeRelationship;
import com.isc.edrak.graph.RelationshipState;
import com.isc.edrak.graph.RelationshipType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A relationship as reported back. It carries its lifecycle state because an
 * asserted edge and a confirmed one are different things: only the second is
 * drawn in the graph (ADR-009).
 */
public record RelationshipResponse(
        UUID id,
        String publicId,
        RelationshipType relationshipType,
        CanonicalObjectType sourceObjectType,
        UUID sourceObjectId,
        CanonicalObjectType targetObjectType,
        UUID targetObjectId,
        RelationshipState state,
        List<String> domainCodes,
        BigDecimal confidence,
        String createdBy,
        Instant createdAt,
        String validatedBy,
        Instant validatedAt,
        String decisionReason,
        String rationale,
        String sourcePublicId,
        String targetPublicId) {

    public static RelationshipResponse from(KnowledgeRelationship relationship) {
        return from(relationship, null, null);
    }

    public static RelationshipResponse from(KnowledgeRelationship relationship,
                                            String sourcePublicId, String targetPublicId) {
        return new RelationshipResponse(
                relationship.getId(),
                relationship.getPublicId(),
                relationship.getRelationshipType(),
                relationship.getSourceObjectType(),
                relationship.getSourceObjectId(),
                relationship.getTargetObjectType(),
                relationship.getTargetObjectId(),
                relationship.getState(),
                relationship.getDomainCodes(),
                relationship.getConfidence(),
                relationship.getCreatedBy(),
                relationship.getCreatedAt(),
                relationship.getValidatedBy(),
                relationship.getValidatedAt(),
                relationship.getDecisionReason(),
                relationship.getRationale(),
                sourcePublicId,
                targetPublicId);
    }
}
