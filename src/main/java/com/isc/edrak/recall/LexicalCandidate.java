package com.isc.edrak.recall;

import java.util.UUID;

/**
 * A candidate found by lexical search (section 11, step 6).
 *
 * @param canonicalObjectId the knowledge entry
 * @param versionId         the specific version row that matched
 * @param version           its version number
 * @param rank              PostgreSQL {@code ts_rank}, normalised to [0,1]
 */
public record LexicalCandidate(UUID canonicalObjectId, UUID versionId, long version, double rank) {
}
