package com.isc.edrak.ingestion;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The M2 baseline extractor: deterministic, no model call.
 *
 * <p>It classifies each segment by the linguistic form of the claim it makes —
 * obligation language yields a RULE, sequence language a PROCEDURE, and so on
 * (section 8.1) — and proposes it as a typed object citing exactly the segment
 * it came from.
 *
 * <p>Why this rather than an LLM now: section 2 requires model independence, so
 * the pipeline must work with the model as a replaceable adapter. Shipping the
 * deterministic implementation first proves that the governance path — propose,
 * screen, route, confirm — is correct and testable without an API key, a cost
 * per document, or a non-reproducible result. An LLM extractor is additive: it
 * implements {@link CognitiveExtractor} and is declared as a bean, and
 * {@link ExtractionConfiguration} then stops registering this one.
 *
 * <p>Its confidence is deliberately modest. A rule-based reading of a sentence
 * is a reasonable candidate for a human to look at, not a strong claim about
 * what a document means, and a validator should see it that way.
 */
public class RuleBasedCognitiveExtractor implements CognitiveExtractor {

    static final String METHOD = "rule-based-extractor";
    static final String VERSION = "1.0";
    private static final BigDecimal CONFIDENCE = new BigDecimal("0.4000");

    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?])\\s+");
    private static final int MAX_TITLE_LENGTH = 160;

    // Word forms matter: matching is whole-word, so every inflection an
    // obligation is actually written in has to be listed. "require" was missing
    // and a policy rule was filed as a procedure because of it.
    private static final Set<String> OBLIGATION = Set.of(
            "must", "shall", "require", "required", "requires", "requiring",
            "mandatory", "prohibited", "may not", "must not", "is not permitted");
    private static final Set<String> SEQUENCE = Set.of(
            "step", "steps", "first", "then", "next", "finally", "procedure",
            "follows", "before", "after");
    private static final Set<String> DECISION = Set.of(
            "decided", "selected", "approved", "agreed", "committee", "resolved",
            "chose", "rejected the");
    private static final Set<String> RELATION = Set.of(
            "governs", "depends on", "relates to", "owned by", "applies to",
            "is part of", "supersedes");
    private static final Set<String> OUTCOME = Set.of(
            "reduced", "increased", "improved", "resulted in", "led to",
            "outcome", "measured");

    @Override
    public String method() {
        return METHOD;
    }

    @Override
    public String version() {
        return VERSION;
    }

    @Override
    public List<ExtractionCandidate> extract(List<SourceSegment> segments) {
        var candidates = new ArrayList<ExtractionCandidate>();
        for (var index = 0; index < segments.size(); index++) {
            var segment = segments.get(index);
            var text = segment.text().strip();
            if (text.isEmpty()) {
                continue;
            }
            candidates.add(new ExtractionCandidate(
                    classify(text),
                    titleOf(text),
                    text,
                    null,
                    List.of(),
                    CONFIDENCE,
                    List.of(index)));
        }
        return candidates;
    }

    /**
     * Order matters: obligation language outranks sequence language, because a
     * procedural step that says "must" is a rule about how the step is done,
     * and misfiling it as a procedure loses that.
     */
    private ExtractionClass classify(String text) {
        var lower = text.toLowerCase(Locale.ROOT);
        if (containsAny(lower, OBLIGATION)) {
            return ExtractionClass.RULE;
        }
        if (containsAny(lower, DECISION)) {
            return ExtractionClass.DECISION;
        }
        if (containsAny(lower, OUTCOME)) {
            return ExtractionClass.LEARNING;
        }
        if (containsAny(lower, RELATION)) {
            return ExtractionClass.RELATIONSHIP;
        }
        if (containsAny(lower, SEQUENCE)) {
            return ExtractionClass.PROCEDURE;
        }
        return ExtractionClass.FACT;
    }

    private boolean containsAny(String lowerText, Set<String> markers) {
        return markers.stream().anyMatch(marker -> containsWord(lowerText, marker));
    }

    /**
     * Whole-word matching. Substring matching would classify "steps" from
     * "footsteps" and "must" from "mustard"; a validator reviewing a
     * misclassified claim loses trust in the whole queue.
     */
    private boolean containsWord(String lowerText, String marker) {
        var position = lowerText.indexOf(marker);
        while (position >= 0) {
            var beforeOk = position == 0 || !Character.isLetterOrDigit(lowerText.charAt(position - 1));
            var end = position + marker.length();
            var afterOk = end >= lowerText.length() || !Character.isLetterOrDigit(lowerText.charAt(end));
            if (beforeOk && afterOk) {
                return true;
            }
            position = lowerText.indexOf(marker, position + 1);
        }
        return false;
    }

    private String titleOf(String text) {
        var firstSentence = SENTENCE_END.split(text, 2)[0].strip();
        var title = firstSentence.isEmpty() ? text.strip() : firstSentence;
        if (title.length() <= MAX_TITLE_LENGTH) {
            return title;
        }
        var cut = title.lastIndexOf(' ', MAX_TITLE_LENGTH);
        return title.substring(0, cut < 40 ? MAX_TITLE_LENGTH : cut).strip();
    }
}
