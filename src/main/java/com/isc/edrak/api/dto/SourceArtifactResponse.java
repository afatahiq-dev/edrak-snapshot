package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.source.SourceArtifact;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** A registered source document as the API returns it ({@link RegisterSourceRequest}). */
public record SourceArtifactResponse(
        UUID id,
        String publicId,
        String sha256,
        String objectUri,
        String mimeType,
        String sourceDepartment,
        String businessOwner,
        Classification classification,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        Instant receivedAt,
        String kind,
        String sessionId,
        List<String> participantFunctions,
        String protocolVersion) {

    public static SourceArtifactResponse from(SourceArtifact artifact) {
        return new SourceArtifactResponse(
                artifact.getId(),
                artifact.getPublicId(),
                artifact.getSha256(),
                artifact.getObjectUri(),
                artifact.getMimeType(),
                artifact.getSourceDepartment(),
                artifact.getBusinessOwner(),
                artifact.getClassification(),
                artifact.getEffectiveFrom(),
                artifact.getEffectiveTo(),
                artifact.getReceivedAt(),
                artifact.getKind() == null ? null : artifact.getKind().name(),
                artifact.getSessionId(),
                artifact.getParticipantFunctions(),
                artifact.getProtocolVersion());
    }
}
