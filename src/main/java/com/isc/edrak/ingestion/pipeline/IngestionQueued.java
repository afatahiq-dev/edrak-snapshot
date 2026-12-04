package com.isc.edrak.ingestion.pipeline;

import java.util.UUID;

/**
 * What travels through the queue: the job's identity and nothing else. The
 * record is the truth, the bytes are in object storage, and the actor reads
 * both — so a message lost between the upload and the actor loses nothing
 * the sweep cannot find again.
 *
 * @param correlationId the upload's correlation id (section 19), restored on
 *                      the actor's thread so the stages log under it
 */
public record IngestionQueued(UUID jobId, String publicId, String correlationId) {
}
