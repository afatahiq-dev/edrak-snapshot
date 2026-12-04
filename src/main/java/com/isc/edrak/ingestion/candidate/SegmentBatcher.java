package com.isc.edrak.ingestion.candidate;

import com.isc.edrak.ingestion.SourceSegment;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a document's segments into runs that fit one model call.
 *
 * <p>Batches are contiguous and in document order, and a batch carries the
 * segments' indexes into the whole document, never a renumbering. A citation
 * therefore means the same thing whichever call produced it, which is what
 * provenance needs (C1 measure 7) and what lets the pipeline resolve
 * {@code segmentIndexes} to fragments without knowing batching happened.
 *
 * <p>The cost of batching is context: a rule in batch two cannot cite its
 * condition in batch one. The defaults are generous for that reason, and a
 * segment longer than the character budget is offered alone rather than cut,
 * because a cut segment would make the verbatim evidence check meaningless.
 */
final class SegmentBatcher {

    private SegmentBatcher() {
    }

    /** @return lists of indexes into {@code segments}, in order, covering every non-blank segment */
    static List<List<Integer>> batch(List<SourceSegment> segments, int maxSegments, int maxCharacters) {
        var batches = new ArrayList<List<Integer>>();
        var current = new ArrayList<Integer>();
        var characters = 0;
        for (var index = 0; index < segments.size(); index++) {
            var text = segments.get(index).text();
            if (text == null || text.isBlank()) {
                continue;
            }
            var length = text.length();
            var full = !current.isEmpty()
                    && (current.size() >= maxSegments || characters + length > maxCharacters);
            if (full) {
                batches.add(List.copyOf(current));
                current.clear();
                characters = 0;
            }
            current.add(index);
            characters += length;
        }
        if (!current.isEmpty()) {
            batches.add(List.copyOf(current));
        }
        return batches;
    }
}
