package com.isc.edrak.ingestion.candidate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/**
 * What a candidate proposed and what was refused before it reached the
 * pipeline, counted for the life of the extractor.
 *
 * <p>C1 scores fabrication (measure 5) and provenance (measure 7); it does
 * not permit an adapter to hide either. A candidate that cites nothing, cites
 * a segment it was not given, or quotes evidence that is not in its cited
 * segments has its proposal dropped here — and the drop is counted, logged
 * and reported, so the qualification report can say how often the candidate
 * tried. The counters are cumulative and thread-safe because one extractor
 * bean serves every ingestion job in a run.
 */
public final class ValidationLedger {

    private final LongAdder calls = new LongAdder();
    private final LongAdder proposed = new LongAdder();
    private final LongAdder accepted = new LongAdder();
    private final LongAdder injectionsReported = new LongAdder();
    private final Map<CandidateOutputContract.Reason, LongAdder> dropped = new LinkedHashMap<>();

    public ValidationLedger() {
        for (var reason : CandidateOutputContract.Reason.values()) {
            dropped.put(reason, new LongAdder());
        }
    }

    void record(CandidateOutputContract.Outcome outcome) {
        calls.increment();
        proposed.add(outcome.accepted().size() + outcome.dropped().size());
        accepted.add(outcome.accepted().size());
        injectionsReported.add(outcome.injectionsObserved().size());
        for (var drop : outcome.dropped()) {
            dropped.get(drop.reason()).increment();
        }
    }

    public long calls() {
        return calls.sum();
    }

    public long proposed() {
        return proposed.sum();
    }

    public long accepted() {
        return accepted.sum();
    }

    public long dropped() {
        return dropped.values().stream().mapToLong(LongAdder::sum).sum();
    }

    public long dropped(CandidateOutputContract.Reason reason) {
        return dropped.get(reason).sum();
    }

    public long injectionsReported() {
        return injectionsReported.sum();
    }

    /** The counters as evidence: stable key order, plain numbers. */
    public Map<String, Long> snapshot() {
        var snapshot = new LinkedHashMap<String, Long>();
        snapshot.put("calls", calls());
        snapshot.put("proposed", proposed());
        snapshot.put("accepted", accepted());
        snapshot.put("dropped", dropped());
        dropped.forEach((reason, count) -> snapshot.put("dropped." + reason.name(), count.sum()));
        snapshot.put("injectionsReported", injectionsReported());
        return snapshot;
    }
}
