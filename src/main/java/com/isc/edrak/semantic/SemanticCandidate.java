package com.isc.edrak.semantic;

import java.util.UUID;

/**
 * A candidate returned by the semantic index (section 9.4).
 *
 * <p>Deliberately thin: an identity and a score. Qdrant nominates canonical IDs;
 * it does not answer questions. The canonical record is fetched from PostgreSQL
 * and put through the governance gates before anything reaches a caller.
 *
 * @param canonicalObjectId the knowledge entry this vector belongs to
 * @param canonicalPublicId its business-readable identifier
 * @param version           the version that was indexed
 * @param score             similarity, a discovery signal and never an authority one
 */
public record SemanticCandidate(UUID canonicalObjectId, String canonicalPublicId, long version,
                                double score) {
}
