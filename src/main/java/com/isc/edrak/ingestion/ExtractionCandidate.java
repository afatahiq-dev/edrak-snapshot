package com.isc.edrak.ingestion;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * A typed cognitive object an extractor proposes, before it is persisted
 * (specification section 8.1).
 *
 * @param extractionClass  what kind of claim this is
 * @param title            short statement of the claim
 * @param content          the claim itself
 * @param structuredContent optional structured form
 * @param conceptCodes     concepts the claim touches
 * @param confidence       the extractor's own confidence, never an authority signal
 * @param segmentIndexes   indexes into the segment list this claim came from
 */
public record ExtractionCandidate(
        ExtractionClass extractionClass,
        String title,
        String content,
        Map<String, Object> structuredContent,
        List<String> conceptCodes,
        BigDecimal confidence,
        List<Integer> segmentIndexes) {

    public ExtractionCandidate {
        conceptCodes = conceptCodes == null ? List.of() : List.copyOf(conceptCodes);
        segmentIndexes = segmentIndexes == null ? List.of() : List.copyOf(segmentIndexes);
    }
}
