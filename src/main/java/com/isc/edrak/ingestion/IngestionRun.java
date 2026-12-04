package com.isc.edrak.ingestion;

import com.isc.edrak.source.SourceFragment;

import java.util.List;
import java.util.UUID;

/**
 * What one pass through the pipeline carries between stages, in memory.
 *
 * <p>The durable truth is the job and what the stages wrote — the artifact,
 * the fragments, the proposals. This holds the in-flight values so a stage
 * need not recompute what the previous one just produced: the bytes, the
 * parsed document, the segments, the candidates. Every field is optional;
 * {@link IngestionStages} recomputes any that is missing from the record, so
 * a run that starts mid-way (a lost actor, a process restart) reaches the
 * same result as one that never stopped.
 */
public final class IngestionRun {

    private final UUID jobId;
    private byte[] content;
    private ParsedDocument parsed;
    private List<SourceSegment> segments;
    private List<SourceFragment> fragments;
    private List<ExtractionCandidate> candidates;

    public IngestionRun(UUID jobId) {
        this.jobId = jobId;
    }

    /** A run that already holds the bytes: the synchronous path, which has them in hand. */
    public static IngestionRun of(IngestionJob job, byte[] content) {
        var run = new IngestionRun(job.getId());
        run.content = content;
        return run;
    }

    public UUID jobId() {
        return jobId;
    }

    byte[] content() {
        return content;
    }

    void content(byte[] value) {
        this.content = value;
    }

    ParsedDocument parsed() {
        return parsed;
    }

    void parsed(ParsedDocument value) {
        this.parsed = value;
    }

    List<SourceSegment> segments() {
        return segments;
    }

    void segments(List<SourceSegment> value) {
        this.segments = value;
    }

    List<SourceFragment> fragments() {
        return fragments;
    }

    void fragments(List<SourceFragment> value) {
        this.fragments = value;
    }

    List<ExtractionCandidate> candidates() {
        return candidates;
    }

    void candidates(List<ExtractionCandidate> value) {
        this.candidates = value;
    }
}
