package com.isc.edrak.ingestion.candidate;

import com.isc.edrak.ingestion.CognitiveExtractor;
import com.isc.edrak.ingestion.ExtractionCandidate;
import com.isc.edrak.ingestion.SourceSegment;
import com.isc.edrak.wire.WireTap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A remote comprehension agent — Labeeb, in the observation of 2026-09-15 —
 * as a C1 candidate, under that note's contract.
 *
 * <p>Direction: EdrakQi calls the agent with the segments it has already
 * hashed, stored and parsed; the agent returns candidates; the agent never
 * writes to EdrakQi and holds no identity inside it. The credential is an
 * outbound bearer from the environment. The wire is
 * {@code POST {segments: [{index, text}]}} → {@code {candidates: [...],
 * version?, promptHash?}}, and the candidates are checked by the same
 * {@link CandidateOutputContract} as every in-process model: a claim that
 * cites nothing, cites what it was not given, or quotes what is not there
 * is dropped and counted here, whatever the agent's own reasoning said.
 *
 * <p>Identity: {@code method()} is {@code remote:<name>}; {@code version()}
 * is the agent's declared version, with its prompt hash when it gives one.
 * A qualification run pins the version in configuration and every response
 * must declare the same one — an agent that changes underneath a run is a
 * different candidate, and the run stops rather than mixing two. Left
 * unpinned, the first response's declaration is taken and held for the
 * life of the extractor, so the same rule applies from the second call on.
 *
 * <p>On the wire (ADR-073). Each call is one row on {@link WireTap}: channel
 * HTTP, OUTBOUND, endpoint the agent's name, the segments as sent and the
 * agent's answer as written, with its status — heard before the contract
 * judges it, so a reader sees what the agent said and not what survived. The
 * bearer is a header and never on it.
 */
public class RemoteCognitiveExtractor implements CognitiveExtractor {

    private static final Logger log = LoggerFactory.getLogger(RemoteCognitiveExtractor.class);

    private final ExtractorProperties.Remote settings;
    private final HttpJson http;
    private final CandidateOutputContract contract;
    private final ValidationLedger ledger = new ValidationLedger();
    private volatile String declaredVersion;
    private final WireTap wire;

    public RemoteCognitiveExtractor(HttpClient client, ObjectMapper json, ExtractorProperties.Remote settings) {
        this(client, json, settings, null);
    }

    /** The same, heard on {@code wire} (null: heard by nobody). */
    public RemoteCognitiveExtractor(HttpClient client, ObjectMapper json, ExtractorProperties.Remote settings,
                                    WireTap wire) {
        this.wire = wire;
        this.settings = settings;
        this.http = new HttpJson(client, json, settings.timeout());
        this.contract = new CandidateOutputContract(json);
        this.declaredVersion = settings.version();
    }

    @Override
    public String method() {
        return "remote:" + settings.name();
    }

    @Override
    public String version() {
        var version = declaredVersion;
        return version == null ? "unpinned" : version;
    }

    public ValidationLedger ledger() {
        return ledger;
    }

    @Override
    public List<ExtractionCandidate> extract(List<SourceSegment> segments) {
        var offered = new HashSet<Integer>();
        var wire = new ArrayList<Map<String, Object>>();
        for (var index = 0; index < segments.size(); index++) {
            var text = segments.get(index).text();
            if (text == null || text.isBlank()) {
                continue;
            }
            offered.add(index);
            var segment = new LinkedHashMap<String, Object>();
            segment.put("index", index);
            segment.put("text", text);
            wire.add(segment);
        }
        var body = Map.of("segments", wire);
        var headers = settings.token() == null ? Map.<String, String>of()
                : Map.of("Authorization", "Bearer " + settings.token());
        var began = System.nanoTime();
        var heard = new Object[2];
        JsonNode response;
        try {
            response = http.post(settings.url(), headers, body, method(), (status, text) -> {
                heard[0] = status;
                heard[1] = text;
            });
        } catch (RuntimeException failed) {
            onTheWire(body, heard, failed.getMessage(), began);
            throw failed;
        }
        onTheWire(body, heard, null, began);
        holdVersion(response);

        var outcome = contract.check(response, segments, offered);
        ledger.record(outcome);
        log.info("{} ({}) read {} segments: {} proposed, {} accepted, {} dropped.", method(), version(),
                offered.size(), outcome.accepted().size() + outcome.dropped().size(),
                outcome.accepted().size(), outcome.dropped().size());
        for (var drop : outcome.dropped()) {
            log.warn("{} proposal dropped ({}): {}", method(), drop.reason(), drop.detail());
        }
        return outcome.accepted();
    }

    /** What the wire calls a call to the agent. */
    static final String WIRE_OPERATION = "comprehend";

    /**
     * Records one call on the wire, and never lets doing so affect it. ANSWERED
     * for a 2xx — whatever the contract later makes of it — REFUSED for a 4xx,
     * FAILED for anything else or no answer at all.
     */
    private void onTheWire(Map<String, ?> body, Object[] heard, String failure, long began) {
        if (wire == null || !wire.enabled()) {
            return;
        }
        try {
            var status = heard[0] instanceof Integer s ? s : null;
            var request = new LinkedHashMap<String, Object>();
            request.put("method", "POST");
            request.put("path", java.net.URI.create(settings.url()).getPath());
            request.put("sent", body);
            // A 2xx whose body EdrakQi could not read is still the agent's
            // answer; the failure rides beside it as the error text.
            var outcome = status != null && status / 100 == 2 ? WireTap.Outcome.ANSWERED
                    : status != null && status / 100 == 4 ? WireTap.Outcome.REFUSED
                    : WireTap.Outcome.FAILED;
            wire.record(WireTap.Channel.HTTP, WireTap.Direction.OUTBOUND, WIRE_OPERATION, null,
                    com.isc.edrak.session.OriginSession.current(), null, settings.name(), request,
                    (String) heard[1], outcome, failure, (System.nanoTime() - began) / 1_000_000L, status);
        } catch (RuntimeException notRecorded) {
            log.warn("The wire was not recorded for {}: {}", method(), notRecorded.getMessage());
        }
    }

    private void holdVersion(JsonNode response) {
        var declared = response.path("version");
        if (!declared.isString() || declared.stringValue().isBlank()) {
            return;
        }
        var version = declared.stringValue().strip();
        var promptHash = response.path("promptHash");
        if (promptHash.isString() && !promptHash.stringValue().isBlank()) {
            version = version + "@" + promptHash.stringValue().strip();
        }
        var held = declaredVersion;
        if (held == null) {
            declaredVersion = version;
            log.info("{} declared its version as {}; held for the life of this extractor.", method(), version);
        } else if (!held.equals(version)) {
            throw new CandidateResponseException(method() + " declared version " + version
                    + " but this run is pinned to " + held + "; a candidate may not change under a run.");
        }
    }
}
