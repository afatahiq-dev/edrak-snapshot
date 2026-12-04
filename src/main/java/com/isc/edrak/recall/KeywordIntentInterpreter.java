package com.isc.edrak.recall;

import com.isc.edrak.common.TextSimilarity;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.security.CallerIdentity;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The M4 baseline interpreter: deterministic, no model call.
 *
 * <p>It does three things a model would otherwise be asked to do, and does them
 * from the text alone: pulls out the significant terms that drive lexical
 * search, resolves the date the answer must hold on, and notices when the
 * caller has asked about the past rather than about now.
 *
 * <p>Temporal intent is the one worth being careful about. "What is the refund
 * window" and "what was the refund window in 2025" are different questions, and
 * answering the second with today's policy is not a ranking error — it is a
 * wrong answer. So an explicit date in the question moves the effective-date
 * gate rather than merely influencing a score.
 *
 * <p>What it deliberately does not do is guess domains. Domain drives the
 * authority filter, and inferring one from loose keywords would silently narrow
 * or widen what a caller is allowed to see. An unstated domain means all the
 * domains the caller may read, which is the safe reading.
 */
public class KeywordIntentInterpreter implements IntentInterpreter {

    static final String NAME = "keyword-intent-interpreter";

    /** A bare year, or an ISO date, anywhere in the question. */
    private static final Pattern ISO_DATE = Pattern.compile("\\b(\\d{4}-\\d{2}-\\d{2})\\b");
    private static final Pattern YEAR = Pattern.compile("\\b(19|20)(\\d{2})\\b");

    private static final List<String> HISTORY_MARKERS = List.of(
            "used to", "previously", "historically", "superseded", "former",
            "old version", "past version", "history of", "before the change");

    private static final List<String> PAST_TENSE_MARKERS = List.of(
            "was", "were", "did", "had");

    private final Clock clock;

    public KeywordIntentInterpreter(Clock clock) {
        this.clock = clock;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public RecallIntent interpret(RecallQuery query, CallerIdentity caller) {
        var question = query.question() == null ? "" : query.question().strip();
        var lower = question.toLowerCase(Locale.ROOT);
        var today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);

        var statedDate = statedDate(question);
        var wantsHistory = query.includeSuperseded() || mentionsHistory(lower);

        var asOf = query.asOf() != null ? query.asOf() : statedDate.orElse(today);
        var temporalIntent = wantsHistory
                ? RecallIntent.TemporalIntent.HISTORICAL
                : (query.asOf() != null || statedDate.isPresent()
                        ? RecallIntent.TemporalIntent.AS_OF
                        : RecallIntent.TemporalIntent.CURRENT);

        // Reaching outside default recall is explicit intent, and it is
        // authorized separately: the engine still refuses a caller who may not
        // read what history contains (section 6.2).
        // Default recall is confirmed-only and stays that way: asked what the
        // enterprise knows, the honest answer never includes drafts. Reaching
        // outside it is an explicit act, and reaching into proposals is one the
        // caller must also be entitled to make.
        var states = new java.util.ArrayList<LifecycleState>();
        states.add(LifecycleState.CONFIRMED);
        if (wantsHistory) {
            states.add(LifecycleState.SUPERSEDED);
        }
        if (query.includeProposed() && caller.mayReadProposals()) {
            states.add(LifecycleState.PROPOSED);
        }

        return new RecallIntent(
                question,
                significantTerms(question),
                query.domains(),
                states,
                asOf,
                temporalIntent,
                NAME);
    }

    /**
     * A date in the question moves the effective-date gate. A bare year is read
     * as its last day, because "what was the policy in 2025" asks about the
     * state of things as that year ended, not as it began.
     */
    private java.util.Optional<LocalDate> statedDate(String question) {
        var isoMatcher = ISO_DATE.matcher(question);
        if (isoMatcher.find()) {
            try {
                return java.util.Optional.of(LocalDate.parse(isoMatcher.group(1)));
            } catch (DateTimeParseException ignored) {
                // A malformed date is not a date; fall through to the year.
            }
        }
        var yearMatcher = YEAR.matcher(question);
        if (yearMatcher.find()) {
            var year = Integer.parseInt(yearMatcher.group(1) + yearMatcher.group(2));
            var today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
            if (year < today.getYear()) {
                return java.util.Optional.of(LocalDate.of(year, 12, 31));
            }
        }
        return java.util.Optional.empty();
    }

    private boolean mentionsHistory(String lowerQuestion) {
        if (HISTORY_MARKERS.stream().anyMatch(lowerQuestion::contains)) {
            return true;
        }
        // Past tense alone is weak evidence, and only counts alongside a date:
        // "what was the rule" is usually just phrasing, "what was the rule in
        // 2025" is a question about history.
        return PAST_TENSE_MARKERS.stream()
                .anyMatch(marker -> lowerQuestion.matches(".*\\b" + marker + "\\b.*"))
                && YEAR.matcher(lowerQuestion).find();
    }

    private List<String> significantTerms(String question) {
        return new ArrayList<>(TextSimilarity.significantTokens(question)).stream()
                .sorted()
                .toList();
    }
}
