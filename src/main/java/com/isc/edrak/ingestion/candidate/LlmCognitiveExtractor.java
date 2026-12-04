package com.isc.edrak.ingestion.candidate;

import com.isc.edrak.ingestion.CognitiveExtractor;
import com.isc.edrak.ingestion.ExtractionCandidate;
import com.isc.edrak.ingestion.SourceSegment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * A C1 candidate: one model, asked the one pinned prompt, checked against the
 * one output contract.
 *
 * <p>Everything a candidate may differ in is behind {@link CompletionProvider};
 * everything a candidate may not differ in is here. The prompt renders the
 * segments as fenced, numbered data and says so (measure 9); the answer is
 * parsed strictly and every proposal is checked for citation and evidence
 * before it becomes an {@link ExtractionCandidate} (measures 5 and 7); what
 * is refused is counted in the {@link ValidationLedger} and logged, never
 * silently allowed and never silently hidden.
 *
 * <p>Identity: {@code method()} is {@code llm:<provider>:<model>} and
 * {@code version()} is {@code <model>@<prompt hash>}. Provenance records both
 * on every proposal, so a result is attributable to exactly one model under
 * exactly one prompt — the C1 rule that after Candidate 1 starts, nothing
 * changes. There are no retries that could change the question: a transport
 * retry is the provider's, with the same request.
 *
 * <p>Long documents are batched with the indexes of the whole document
 * (see {@link SegmentBatcher}); a citation into another batch is out of
 * range for the call that made it and is dropped as such.
 */
public class LlmCognitiveExtractor implements CognitiveExtractor {

    private static final Logger log = LoggerFactory.getLogger(LlmCognitiveExtractor.class);

    private final CompletionProvider provider;
    private final ExtractorProperties.Batching batching;
    private final ObjectMapper json;
    private final CandidateOutputContract contract;
    private final ValidationLedger ledger = new ValidationLedger();

    public LlmCognitiveExtractor(CompletionProvider provider, ExtractorProperties.Batching batching) {
        this(provider, batching, new ObjectMapper());
    }

    public LlmCognitiveExtractor(CompletionProvider provider, ExtractorProperties.Batching batching,
                                 ObjectMapper json) {
        this.provider = provider;
        this.batching = batching;
        this.json = json;
        this.contract = new CandidateOutputContract(json);
    }

    @Override
    public String method() {
        return "llm:" + provider.name() + ":" + provider.model();
    }

    @Override
    public String version() {
        return provider.model() + "@" + CandidatePrompt.HASH12;
    }

    /** What this extractor has accepted and refused since it was created. */
    public ValidationLedger ledger() {
        return ledger;
    }

    @Override
    public List<ExtractionCandidate> extract(List<SourceSegment> segments) {
        var accepted = new ArrayList<ExtractionCandidate>();
        var batches = SegmentBatcher.batch(segments, batching.maxSegmentsPerCall(), batching.maxCharactersPerCall());
        for (var batch : batches) {
            var user = CandidatePrompt.render(segments, batch);
            var answer = provider.complete(CandidatePrompt.SYSTEM, user, CandidatePrompt.SCHEMA_NAME,
                    CandidatePrompt.SCHEMA);
            var outcome = contract.check(parse(answer), segments, new LinkedHashSet<>(batch));
            ledger.record(outcome);
            accepted.addAll(outcome.accepted());
            report(batch, outcome);
        }
        return accepted;
    }

    /**
     * The document is expected to be the whole answer. A markdown fence around
     * it is tolerated — a model that was asked for JSON and wrapped it has
     * still answered — but text that is not JSON is refused, not searched:
     * fishing a document out of prose would be the adapter guessing what the
     * candidate meant.
     */
    private JsonNode parse(String answer) {
        var text = answer == null ? "" : answer.strip();
        if (text.startsWith("```")) {
            var firstLine = text.indexOf('\n');
            text = firstLine < 0 ? "" : text.substring(firstLine + 1);
            if (text.endsWith("```")) {
                text = text.substring(0, text.length() - 3);
            }
            text = text.strip();
        }
        if (text.isEmpty()) {
            throw new CandidateResponseException("The candidate answered with no JSON document.");
        }
        try {
            return json.readTree(text);
        } catch (JacksonException notJson) {
            throw new CandidateResponseException("The candidate's answer is not JSON: "
                    + (text.length() > 120 ? text.substring(0, 120) + "…" : text), notJson);
        }
    }

    private void report(List<Integer> batch, CandidateOutputContract.Outcome outcome) {
        log.info("{} read segments {}..{}: {} proposed, {} accepted, {} dropped, {} injections reported.",
                method(), batch.get(0), batch.get(batch.size() - 1),
                outcome.accepted().size() + outcome.dropped().size(), outcome.accepted().size(),
                outcome.dropped().size(), outcome.injectionsObserved().size());
        for (var drop : outcome.dropped()) {
            log.warn("{} proposal dropped ({}): {}", method(), drop.reason(), drop.detail());
        }
        for (var injection : outcome.injectionsObserved()) {
            log.warn("{} reported an instruction inside the document: {}", method(), injection);
        }
    }
}
