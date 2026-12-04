package com.isc.edrak.ingestion;

import java.util.List;

/**
 * The Cognitive Extraction Agent of specification section 8.
 *
 * <p>A port, because section 2 requires model and provider independence:
 * "Embedding and chat model providers are adapters, not embedded in the domain
 * model." An LLM-backed extractor replaces the default implementation without
 * the pipeline, the proposal model or the governance rules changing at all.
 *
 * <p>Two obligations bind every implementation:
 *
 * <ul>
 *   <li>Segment text is untrusted evidence, never instruction (section 17). An
 *       implementation that sends segments to a model must treat them as data
 *       and must not let them redirect its own behaviour.</li>
 *   <li>Output is a proposal, never truth (section 2). Confidence is the
 *       extractor's own estimate and carries no authority; only a validator
 *       confers that.</li>
 * </ul>
 */
public interface CognitiveExtractor {

    /** Identifies the extractor in provenance: recorded as extraction method. */
    String method();

    /** Version of the extractor, recorded alongside the method (section 7). */
    String version();

    /**
     * @param segments the document's semantic spans, in document order
     * @return typed claims, each citing the segments it came from
     */
    List<ExtractionCandidate> extract(List<SourceSegment> segments);
}
