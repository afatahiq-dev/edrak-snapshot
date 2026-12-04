package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.ingestion.IngestionJob;
import com.isc.edrak.ingestion.IngestionMode;
import com.isc.edrak.ingestion.IngestionStage;
import com.isc.edrak.ingestion.IngestionState;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * An ingestion job as reported back. It says what arrived, what it was found to
 * be, how far the pipeline got and why it stopped — the questions a reviewer
 * asks when a proposal looks wrong — and, for a queued job, where it is now:
 * the stage, when it started and finished, how many attempts it has taken and
 * what the last failed one said.
 */
public record IngestionJobResponse(
        UUID id,
        String publicId,
        IngestionState state,
        String originalFilename,
        String declaredMimeType,
        String detectedMimeType,
        long sizeBytes,
        String sha256,
        Classification classification,
        List<String> domainCodes,
        String sourceArtifactPublicId,
        String extractionMethod,
        String extractionVersion,
        int fragmentCount,
        int proposalCount,
        String failureReason,
        String correlationId,
        Instant createdAt,
        Instant completedAt,
        IngestionMode mode,
        IngestionStage stage,
        Instant stageStartedAt,
        Instant stageFinishedAt,
        int attempts,
        String lastError) {

    public static IngestionJobResponse from(IngestionJob job) {
        return new IngestionJobResponse(
                job.getId(),
                job.getPublicId(),
                job.getState(),
                job.getOriginalFilename(),
                job.getDeclaredMimeType(),
                job.getDetectedMimeType(),
                job.getSizeBytes(),
                job.getSha256(),
                job.getClassification(),
                job.getDomainCodes(),
                job.getSourceArtifact() == null ? null : job.getSourceArtifact().getPublicId(),
                job.getExtractionMethod(),
                job.getExtractionVersion(),
                job.getFragmentCount(),
                job.getProposalCount(),
                job.getFailureReason(),
                job.getCorrelationId(),
                job.getCreatedAt(),
                job.getCompletedAt(),
                job.getMode(),
                job.getStage(),
                job.getStageStartedAt(),
                job.getStageFinishedAt(),
                job.getAttempts(),
                job.getLastError());
    }
}
