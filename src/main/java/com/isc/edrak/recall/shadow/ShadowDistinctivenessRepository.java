package com.isc.edrak.recall.shadow;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

/**
 * The shadow period's evidence store (Architecture ruling R-A4-02, 2026-10-02).
 *
 * <p>Read-only in spirit apart from the insert and the later backfill of
 * {@code expectedAnswerability}: nothing in here is consulted by recall, and a
 * row is evidence rather than a verdict.
 */
public interface ShadowDistinctivenessRepository
        extends JpaRepository<ShadowDistinctivenessObservation, UUID> {

    /**
     * The population to review. {@link ShadowAgreement#PASS_FAIL} and
     * {@link ShadowAgreement#FAIL_PASS} are the whole point of the shadow
     * period: the cases where the query-local measure and the corpus-background
     * measure would have parted company.
     */
    List<ShadowDistinctivenessObservation> findByAgreement(ShadowAgreement agreement);

    /** How often a cell of the 2x2 occurred, for the shadow period's summary. */
    long countByAgreement(ShadowAgreement agreement);
}
