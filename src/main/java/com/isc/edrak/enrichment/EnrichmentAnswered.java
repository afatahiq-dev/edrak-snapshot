package com.isc.edrak.enrichment;

import java.util.UUID;

/**
 * An enrichment request about an experience was answered and its suggestions
 * recorded (ADR-053 amendment 1). Published inside the transaction that
 * recorded them, so listeners hear it after that commit.
 *
 * <p>Ids only (ADR-057): a directed session whose map names the experience
 * takes the suggestions into its suggestion pool (BAIP-001 §13). Nothing an
 * expert said is in it, and nothing here goes back to Helix.
 *
 * @param request           the request's {@code ENR-…}
 * @param experienceId      the experience asked about
 * @param experienceRef     its {@code EXP-…}
 * @param experienceVersion the version asked about
 */
public record EnrichmentAnswered(String request, EnrichmentKind kind, UUID experienceId, String experienceRef,
                                 int experienceVersion) {
}
