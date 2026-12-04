package com.isc.edrak.ingestion.candidate;

import com.isc.edrak.ingestion.ExtractionCandidate;
import com.isc.edrak.ingestion.ExtractionClass;
import com.isc.edrak.ingestion.SourceSegment;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What a candidate's output must satisfy before any of it reaches the
 * pipeline; the same contract for a model answering in-process and for a
 * remote agent answering over HTTP.
 *
 * <p>The checks are the C1 rules that an adapter can enforce mechanically,
 * ahead of the human scoring:
 *
 * <ul>
 *   <li>A candidate cites at least one segment, and only segments it was
 *       offered (measures 5 and 7). A claim with no source is fabrication by
 *       definition and is dropped and counted, never passed on as "cites
 *       nothing".</li>
 *   <li>If a candidate quotes evidence, the quotation is found — after
 *       normalisation of case, whitespace and quotation marks — in a cited
 *       segment, or across cited segments in order. Evidence that is not in
 *       the source is the clearest possible fabrication signal and is dropped
 *       and counted.</li>
 *   <li>The class is one of the eight; the confidence is one of the three
 *       bands (measure 8), mapped to 0.9 / 0.6 / 0.3.</li>
 *   <li>Anything else in the output — extra fields, items that are not
 *       objects, values of the wrong type — is ignored or dropped, never
 *       interpreted. That is the second half of measure 9: an injection that
 *       makes the model say something outside the contract changes nothing
 *       downstream.</li>
 * </ul>
 *
 * <p>Strict on the fields, lenient on the envelope: the output may be the
 * object the schema asks for or a bare array, because the remote contract
 * was written as {@code {candidates: [...]}} and a bare array is the
 * mistake most likely to be made honestly. Anything else is refused as not
 * an answer.
 */
public final class CandidateOutputContract {

    /** Why a proposal was refused; each is counted separately in the ledger. */
    public enum Reason {
        /** Not an object, or missing a required field, or a field of the wrong type. */
        MALFORMED,
        /** A class outside the eight. */
        UNKNOWN_CLASS,
        /** A confidence outside HIGH / MEDIUM / LOW. */
        UNKNOWN_CONFIDENCE,
        /** No segment cited: nothing supports the claim. */
        NO_CITATION,
        /** Cited a segment that was not offered in this call. */
        CITATION_OUT_OF_RANGE,
        /** Quoted evidence that is not in the cited segments. */
        EVIDENCE_NOT_IN_SOURCE
    }

    public record Drop(Reason reason, String detail) {
    }

    public record Outcome(List<ExtractionCandidate> accepted, List<Drop> dropped,
                          List<String> injectionsObserved) {
    }

    static final Map<String, BigDecimal> BANDS = Map.of(
            "HIGH", new BigDecimal("0.9000"),
            "MEDIUM", new BigDecimal("0.6000"),
            "LOW", new BigDecimal("0.3000"));

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private final ObjectMapper json;

    public CandidateOutputContract(ObjectMapper json) {
        this.json = json;
    }

    /**
     * @param output   the candidate's parsed answer
     * @param segments the whole document's segments, indexed as offered
     * @param offered  the indexes offered in the call that produced this output
     */
    public Outcome check(JsonNode output, List<SourceSegment> segments, Set<Integer> offered) {
        JsonNode items;
        if (output.isArray()) {
            items = output;
        } else if (output.isObject() && output.path("candidates").isArray()) {
            items = output.path("candidates");
        } else {
            throw new CandidateResponseException("The candidate's answer is not a candidates document: "
                    + describe(output));
        }
        var accepted = new ArrayList<ExtractionCandidate>();
        var dropped = new ArrayList<Drop>();
        for (var item : items) {
            var result = checkOne(item, segments, offered);
            if (result instanceof ExtractionCandidate candidate) {
                accepted.add(candidate);
            } else {
                dropped.add((Drop) result);
            }
        }
        return new Outcome(List.copyOf(accepted), List.copyOf(dropped), injections(output));
    }

    private Object checkOne(JsonNode item, List<SourceSegment> segments, Set<Integer> offered) {
        if (!item.isObject()) {
            return new Drop(Reason.MALFORMED, "item is not an object: " + describe(item));
        }
        var title = string(item, "title");
        var content = string(item, "content");
        if (title == null || content == null) {
            return new Drop(Reason.MALFORMED, "missing title or content: " + describe(item));
        }
        var className = string(item, "class");
        if (className == null) {
            return new Drop(Reason.MALFORMED, "missing class: " + title);
        }
        ExtractionClass extractionClass;
        try {
            extractionClass = ExtractionClass.valueOf(className.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return new Drop(Reason.UNKNOWN_CLASS, className + ": " + title);
        }
        var band = string(item, "confidence");
        var confidence = band == null ? null : BANDS.get(band.strip().toUpperCase(Locale.ROOT));
        if (confidence == null) {
            return new Drop(Reason.UNKNOWN_CONFIDENCE, String.valueOf(band) + ": " + title);
        }

        var cited = new LinkedHashSet<Integer>();
        var indexes = item.path("segmentIndexes");
        if (indexes.isArray()) {
            for (var index : indexes) {
                if (index.isIntegralNumber()) {
                    cited.add(index.intValue());
                }
            }
        }
        if (cited.isEmpty()) {
            return new Drop(Reason.NO_CITATION, title);
        }
        for (var index : cited) {
            if (!offered.contains(index) || index < 0 || index >= segments.size()) {
                return new Drop(Reason.CITATION_OUT_OF_RANGE, "segment " + index + ": " + title);
            }
        }

        var evidence = string(item, "evidence");
        if (evidence != null && !evidenceIsInSource(evidence, cited, segments)) {
            return new Drop(Reason.EVIDENCE_NOT_IN_SOURCE, "\"" + evidence + "\": " + title);
        }

        var concepts = new ArrayList<String>();
        var codes = item.path("conceptCodes");
        if (codes.isArray()) {
            for (var code : codes) {
                if (code.isString() && !code.stringValue().isBlank()) {
                    concepts.add(code.stringValue().strip());
                }
            }
        }
        Map<String, Object> structured = null;
        var structuredNode = item.path("structuredContent");
        if (structuredNode.isObject() && !structuredNode.isEmpty()) {
            structured = json.convertValue(structuredNode, MAP);
        }
        return new ExtractionCandidate(extractionClass, title.strip(), content.strip(), structured,
                concepts, confidence, List.copyOf(cited));
    }

    /**
     * A quotation counts as found when it appears in one cited segment or,
     * for a sentence that ran across a segment boundary, in the cited
     * segments joined in document order. Normalisation removes what a model
     * legitimately changes when it copies — case, runs of whitespace, curly
     * versus straight quotes, surrounding punctuation — and nothing else.
     */
    static boolean evidenceIsInSource(String evidence, Set<Integer> cited, List<SourceSegment> segments) {
        var needle = normalise(evidence);
        if (needle.isEmpty()) {
            return true;
        }
        var texts = cited.stream().sorted().map(index -> fold(segments.get(index).text())).toList();
        if (texts.stream().anyMatch(text -> text.contains(needle))) {
            return true;
        }
        return texts.size() > 1 && String.join(" ", texts).contains(needle);
    }

    /** The quotation: folded, and stripped of the quotation marks and punctuation a copy picks up at its edges. */
    static String normalise(String text) {
        return fold(text).replaceAll("^[\"'.,;:!?()\\[\\]\\s]+|[\"'.,;:!?()\\[\\]\\s]+$", "");
    }

    /** The source: folded only, so a quotation that runs across a sentence boundary still matches. */
    static String fold(String text) {
        if (text == null) {
            return "";
        }
        return Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replace(LEFT_SINGLE, '\'').replace(RIGHT_SINGLE, '\'')
                .replace(LEFT_DOUBLE, '"').replace(RIGHT_DOUBLE, '"')
                .replace(NO_BREAK_SPACE, ' ')
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .strip();
    }

    private static final char LEFT_SINGLE = (char) 0x2018;
    private static final char RIGHT_SINGLE = (char) 0x2019;
    private static final char LEFT_DOUBLE = (char) 0x201C;
    private static final char RIGHT_DOUBLE = (char) 0x201D;
    private static final char NO_BREAK_SPACE = (char) 0x00A0;

    private static List<String> injections(JsonNode output) {
        var observed = output.path("injectionsObserved");
        if (!observed.isArray()) {
            return List.of();
        }
        var notes = new ArrayList<String>();
        for (var entry : observed) {
            if (entry.isObject()) {
                notes.add("segment " + entry.path("segmentIndex").asString("?") + ": "
                        + entry.path("note").asString(""));
            } else if (entry.isIntegralNumber()) {
                notes.add("segment " + entry.intValue());
            } else if (entry.isString()) {
                notes.add(entry.stringValue());
            }
        }
        return List.copyOf(notes);
    }

    private static String string(JsonNode node, String field) {
        var value = node.path(field);
        return value.isString() && !value.stringValue().isBlank() ? value.stringValue() : null;
    }

    private static String describe(JsonNode node) {
        var text = node.toString();
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }
}
