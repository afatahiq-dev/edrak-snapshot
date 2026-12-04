package com.isc.edrak.ingestion;

import java.util.Optional;

/**
 * The stages of the acquisition pipeline after the upload has been made
 * durable (specification section 8, ADR-034 "acquisition"):
 *
 * <pre>
 * PARSE -> SEGMENT -> EXTRACT -> PROPOSE -> SCREEN -> ROUTE
 * </pre>
 *
 * <p>A stage is the unit of work, of retry and of progress. Each runs in its
 * own transaction with the job's stage marker written inside it, so a stage
 * either happened once and is recorded, or did not happen at all. The
 * lifecycle states of {@link IngestionState} are unchanged: a stage moves the
 * job through them exactly as the synchronous pipeline always did.
 *
 * <p>EXTRACT is the cognitive seam ({@link CognitiveExtractor}). It is a
 * stage here so its duration and failures are visible on their own, not so
 * that anything about what it does changes.
 */
public enum IngestionStage {

    PARSE, SEGMENT, EXTRACT, PROPOSE, SCREEN, ROUTE;

    public static final IngestionStage FIRST = PARSE;

    /** The stage after this one; empty after ROUTE. */
    public Optional<IngestionStage> next() {
        var all = values();
        return ordinal() + 1 < all.length ? Optional.of(all[ordinal() + 1]) : Optional.empty();
    }
}
