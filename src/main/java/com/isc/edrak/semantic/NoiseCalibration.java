package com.isc.edrak.semantic;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The noise floor of an embedding profile, measured on texts known to be
 * unrelated and independent of anything ISC holds (ADR-063).
 *
 * <h2>Why not ISC's own corpus</h2>
 *
 * <p>Every background drawn from ISC's corpus failed somewhere on 15 October.
 * The stratified whole-index median fell to 0.2241 on production because its
 * Arabic-to-English strata sit near 0.10 while any Arabic question meets any
 * Arabic experience at 0.19–0.38, and an unrelated takaful question returned
 * an advertising marketplace. A background read from the question's own
 * cosines over the experience plane failed on EdrakDev, where most experiences
 * are about merchant onboarding: the onboarding question is near nearly all of
 * them, so its "background" was its neighbourhood (bar 0.8601), and Merchant
 * Onboarding itself was refused. A domain repository is concentrated by
 * design, and a production corpus is bilingual by design, so neither failure
 * is an accident of one server.
 *
 * <h2>What is measured instead</h2>
 *
 * <p>A small versioned set of business intents from unrelated trades
 * ({@value #CORPUS}), each in English, Modern Standard Arabic and Iraqi
 * Arabic, written the way experience intents are written. Two intents of
 * different trades are unrelated by construction, so the cosine between them
 * — question side embedded as a query, stored side as a document, exactly as
 * recall compares them — is noise for this profile. The cosines are grouped
 * by the scripts of the two sides ({@link TextScript}): Arabic and English
 * texts meet at different levels, which is the cross-lingual defect, and a
 * floor per pair of scripts is what removes it.
 *
 * <p>The floor read from each group is its <strong>99th percentile</strong>:
 * a candidate's meaning stands clear of noise when it is nearer the question
 * than ninety-nine in a hundred pairs of known-unrelated businesses came to
 * each other. Not the maximum, which was tried first (EdrakDev, 15 October,
 * 3-large): each group's maximum was set by one pair of adjacent trades that
 * share a shape — a vet visit and a dental visit (en-en 0.50), a car wash and
 * a parking space (ar-en 0.44), a funeral and an Eid sacrifice (ar-ar 0.59) —
 * so the floor was whatever single accident the set held, and it grows with
 * the size of the set. The 99th percentile does neither. It is also a hard
 * floor in practice: calibration pairs are written in one register, one
 * length and parallel phrasing, so they sit nearer each other than a question
 * sits to an unrelated experience. Every real unrelated cosine measured so far
 * is under it: EdrakDev's nearest unrelated (English–English 0.29,
 * Arabic–English 0.23 against 0.42 and 0.33) and production's takaful question
 * (Arabic–Arabic 0.355 against 0.50).
 *
 * <h2>When it is taken</h2>
 *
 * <p>Once per projection (re-taken when the profile changes), at application
 * start in the background and otherwise on first use, in one batched provider
 * call where the adapter can batch. While it cannot be taken — the vendor is
 * down, the profile has just changed — it is {@link Status#UNAVAILABLE} for
 * thirty seconds and recall sets the cosine aside (R-A4). Never measured under
 * the hashing placeholder, whose recall keeps its fixed blend floor.
 *
 * <p>The calibration texts are public by construction and nothing here
 * describes ISC's memory, but like every floor it goes to the audit detail and
 * is never returned to a caller.
 */
@Service
public class NoiseCalibration {

    private static final Logger log = LoggerFactory.getLogger(NoiseCalibration.class);

    /** The calibration set's identity, recorded with every floor read from it. */
    public static final String CORPUS = "unrelated-intents/v1";

    /** The statistic read from each pair of scripts. */
    public static final String STATISTIC = "p99";

    static final String RESOURCE = "semantic/calibration/unrelated-intents-v1.tsv";

    /** How long a failed calibration stands before it is tried again. */
    static final Duration RETRY_AFTER = Duration.ofSeconds(30);

    /** Whether a floor may be read. */
    public enum Status {
        MEASURED,
        UNAVAILABLE
    }

    /** A pair of scripts: the question's and the candidate's. */
    public record Pair(TextScript query, TextScript candidate) {
        @Override
        public String toString() {
            return name(query) + "-" + name(candidate);
        }

        private static String name(TextScript script) {
            return script == TextScript.ARABIC ? "ar" : "en";
        }
    }

    /** One pair of scripts' unrelated cosines. */
    public record Stats(int pairs, double median, double p99, double max) {
    }

    /** One line of the calibration set. */
    record Line(String id, String lang, String text) {
        TextScript script() {
            return lang.startsWith("ar") ? TextScript.ARABIC : TextScript.LATIN;
        }
    }

    /**
     * A measurement of the noise floor.
     *
     * @param status    whether a floor may be read
     * @param profileId the projection it was taken under
     * @param takenAt   when
     * @param byPair    the unrelated cosines per pair of scripts; empty unless MEASURED
     */
    public record Calibration(Status status, String profileId, Instant takenAt, Map<Pair, Stats> byPair) {

        public static Calibration unavailable(String profileId, Instant at) {
            return new Calibration(Status.UNAVAILABLE, profileId, at, Map.of());
        }

        public boolean measured() {
            return status == Status.MEASURED && !byPair.isEmpty();
        }

        /**
         * The cosine a candidate must exceed: the 99th percentile of the
         * unrelated cosines between texts of these two scripts. A text of mixed or no script has
         * no single floor, so the strictest of all applies. {@code NaN} when
         * not measured.
         */
        public double floor(TextScript query, TextScript candidate) {
            if (!measured()) {
                return Double.NaN;
            }
            if (query.single() && candidate.single()) {
                var stats = byPair.get(new Pair(query, candidate));
                if (stats != null) {
                    return stats.p99();
                }
            }
            return byPair.values().stream().mapToDouble(Stats::p99).max().orElse(Double.NaN);
        }

        /** The record of this measurement for an audit detail. */
        public Map<String, Object> describe() {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("corpus", CORPUS);
            detail.put("status", status.name());
            detail.put("statistic", STATISTIC);
            for (var entry : byPair.entrySet()) {
                var s = entry.getValue();
                detail.put(entry.getKey().toString(), Map.of("pairs", s.pairs(), "median", round(s.median()),
                        "p99", round(s.p99()), "max", round(s.max())));
            }
            return detail;
        }
    }

    private final EmbeddingModel embeddingModel;
    private final Clock clock;
    private final List<Line> lines;
    private final AtomicReference<Calibration> held = new AtomicReference<>();
    private final Object measuring = new Object();

    @Autowired
    public NoiseCalibration(EmbeddingModel embeddingModel, Clock clock) {
        this(embeddingModel, clock, load());
    }

    NoiseCalibration(EmbeddingModel embeddingModel, Clock clock, List<Line> lines) {
        this.embeddingModel = embeddingModel;
        this.clock = clock;
        this.lines = List.copyOf(lines);
    }

    /** Takes the calibration in the background at start, so the first recall does not pay for it. */
    @EventListener(ApplicationReadyEvent.class)
    public void warmUp() {
        if (embeddingModel.profile().provider() == EmbeddingProvider.HASHING) {
            return;
        }
        Thread.ofVirtual().name("noise-calibration").start(() -> {
            try {
                current();
            } catch (RuntimeException failure) {
                log.warn("Noise calibration could not be taken at start: {}", failure.getMessage());
            }
        });
    }

    /** The calibration for the live projection, taken now if it is not held. Never throws. */
    public Calibration current() {
        var profileId = embeddingModel.profile().projectionCompatibilityId();
        var calibration = fresh(profileId);
        if (calibration != null) {
            return calibration;
        }
        synchronized (measuring) {
            calibration = fresh(profileId);
            if (calibration != null) {
                return calibration;
            }
            calibration = measure(profileId);
            held.set(calibration);
            return calibration;
        }
    }

    private Calibration fresh(String profileId) {
        var calibration = held.get();
        if (calibration == null || !calibration.profileId().equals(profileId)) {
            return null;
        }
        if (calibration.status() == Status.MEASURED) {
            return calibration;
        }
        return Duration.between(calibration.takenAt(), clock.instant()).compareTo(RETRY_AFTER) < 0
                ? calibration : null;
    }

    private Calibration measure(String profileId) {
        var now = clock.instant();
        try {
            var texts = lines.stream().map(Line::text).toList();
            var documents = embeddingModel.embedDocuments(texts).stream().map(NoiseCalibration::unit).toList();
            List<float[]> queries;
            if (embeddingModel.profile().asymmetric()) {
                queries = new ArrayList<>(texts.size());
                for (var text : texts) {
                    queries.add(unit(embeddingModel.embedQuery(text)));
                }
            } else {
                queries = documents;
            }
            var cosines = new EnumMap<TextScript, Map<TextScript, List<Double>>>(TextScript.class);
            var top = new LinkedHashMap<Pair, String>();
            var topValue = new LinkedHashMap<Pair, Double>();
            for (var i = 0; i < lines.size(); i++) {
                for (var j = 0; j < lines.size(); j++) {
                    if (lines.get(i).id().equals(lines.get(j).id())) {
                        continue;
                    }
                    var cosine = dot(queries.get(i), documents.get(j));
                    cosines.computeIfAbsent(lines.get(i).script(), k -> new EnumMap<>(TextScript.class))
                            .computeIfAbsent(lines.get(j).script(), k -> new ArrayList<>())
                            .add(cosine);
                    var pair = new Pair(lines.get(i).script(), lines.get(j).script());
                    if (cosine > topValue.getOrDefault(pair, Double.NEGATIVE_INFINITY)) {
                        topValue.put(pair, cosine);
                        top.put(pair, lines.get(i).id() + "/" + lines.get(i).lang() + " ~ "
                                + lines.get(j).id() + "/" + lines.get(j).lang());
                    }
                }
            }
            // Which two intents set each floor: if two trades in the set are
            // closer than intended, this is where it shows.
            log.info("Noise calibration {}: the pair at each maximum: {}", CORPUS, top);
            var byPair = new LinkedHashMap<Pair, Stats>();
            for (var q : List.of(TextScript.ARABIC, TextScript.LATIN)) {
                for (var c : List.of(TextScript.ARABIC, TextScript.LATIN)) {
                    var values = cosines.getOrDefault(q, Map.of()).getOrDefault(c, List.of());
                    if (!values.isEmpty()) {
                        byPair.put(new Pair(q, c), stats(values));
                    }
                }
            }
            var calibration = new Calibration(Status.MEASURED, profileId, now, Map.copyOf(byPair));
            log.info("Noise calibration {} under {}: {}", CORPUS, profileId, calibration.describe());
            return calibration;
        } catch (RuntimeException failure) {
            log.warn("Noise calibration {} could not be taken under {}; experience recall sets the cosine aside "
                    + "until it can (R-A4): {}", CORPUS, profileId, failure.getMessage());
            return Calibration.unavailable(profileId, now);
        }
    }

    private static Stats stats(List<Double> values) {
        var sorted = values.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        return new Stats(sorted.length, quantile(sorted, 0.5), quantile(sorted, 0.99), sorted[sorted.length - 1]);
    }

    static List<Line> load() {
        var resource = new ClassPathResource(RESOURCE);
        String content;
        try (var in = resource.getInputStream()) {
            content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new UncheckedIOException("The noise calibration set " + RESOURCE + " cannot be read", failure);
        }
        var lines = new ArrayList<Line>();
        for (var raw : content.split("\n")) {
            if (raw.isBlank() || raw.startsWith("#")) {
                continue;
            }
            var fields = raw.split("\t");
            if (fields.length != 3) {
                throw new IllegalStateException("Malformed calibration line (want id, lang, text): " + raw);
            }
            lines.add(new Line(fields[0].strip(), fields[1].strip(), fields[2].strip()));
        }
        return lines;
    }

    private static float[] unit(float[] vector) {
        var norm = 0.0;
        for (var v : vector) {
            norm += (double) v * v;
        }
        norm = Math.sqrt(norm);
        if (norm == 0.0) {
            return vector;
        }
        var out = new float[vector.length];
        for (var i = 0; i < vector.length; i++) {
            out[i] = (float) (vector[i] / norm);
        }
        return out;
    }

    private static double dot(float[] a, float[] b) {
        var sum = 0.0;
        for (var i = 0; i < Math.min(a.length, b.length); i++) {
            sum += (double) a[i] * b[i];
        }
        return sum;
    }

    private static double quantile(double[] sorted, double q) {
        var position = q * (sorted.length - 1);
        var lower = (int) Math.floor(position);
        var upper = (int) Math.ceil(position);
        return sorted[lower] + (position - lower) * (sorted[upper] - sorted[lower]);
    }

    private static double round(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }
}
