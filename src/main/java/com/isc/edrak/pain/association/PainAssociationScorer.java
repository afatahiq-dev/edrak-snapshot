package com.isc.edrak.pain.association;

import com.isc.edrak.common.TextSimilarity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * How two pains on the record may be associated, and on what evidence (V176). A pure function of two
 * {@link PainFacts}, like {@code ExperienceSimilarity}: arguable without a database.
 *
 * <h2>Signals</h2>
 * Each is reported with its value, or named in {@code unavailable} when there was nothing to compare — absence is
 * not zero.
 * <ul>
 *   <li><b>lexical</b> — the larger of token Jaccard ({@link TextSimilarity#jaccard}, as the pain intake uses) and
 *       character-trigram Dice over the same folded significant tokens, so Arabic morphology (التاجر / التجار) and
 *       English inflection (driver / drivers) partly match.</li>
 *   <li><b>semantic</b> — embedding cosine, given by the caller; null when the semantic switch is off (ruling M(c)).</li>
 *   <li><b>sameArea</b>, <b>personaOverlap</b> (Jaccard of persona codes), <b>sharedExperiences</b> (the same
 *       {@code EXP-} by pain_relationship), <b>sharedPatterns</b> (a {@code TXP-} naming an experience of each).</li>
 *   <li><b>helixSimilar</b>, <b>helixSymptom</b> — Helix's SIMILAR / MAY_BE_SYMPTOM_OF words about one pain
 *       ({@code pain_relation}) matching the other's statement lexically (1.0 when V173 already named it).</li>
 * </ul>
 *
 * <h2>Kinds — conservative, first rule that holds</h2>
 * <ol>
 *   <li>{@code MAY_BE_SYMPTOM_OF}: only when Helix's MAY_BE_SYMPTOM_OF words about one pain match the other at
 *       {@code helixMatch}. The pain Helix spoke of is the symptom ({@link Assessment#reversed()} when that is the
 *       candidate).</li>
 *   <li>{@code POSSIBLE_SAME_CORE_PAIN}: same area AND a strong text signal (lexical at {@code sameCoreText}, or
 *       semantic at {@code semanticSameCore}, or Helix's SIMILAR words matching) AND at least one structural
 *       corroboration (a shared persona, experience or transaction pattern).</li>
 *   <li>{@code STRUCTURALLY_SIMILAR}: a shared experience or a shared transaction pattern, whatever the words or the
 *       area.</li>
 *   <li>{@code SEMANTICALLY_RELATED}: a text signal alone (lexical at {@code relatedText}, semantic at
 *       {@code semanticRelated}, or Helix's SIMILAR words matching).</li>
 *   <li>otherwise none.</li>
 * </ol>
 * {@code CAUSALLY_RELATED} is never assigned here: similarity, shared structure and embedding distance do not establish
 * causality. Nothing here asserts identity; POSSIBLE_SAME_CORE_PAIN is a question for a person.
 */
public final class PainAssociationScorer {

    public static final String METHOD_LEXICAL_STRUCTURAL = "LEXICAL_STRUCTURAL_V1";
    public static final String METHOD_SEMANTIC_LEXICAL_STRUCTURAL = "SEMANTIC_LEXICAL_STRUCTURAL_V1";
    public static final String BASIS_SIGNALS = "EDRAKQI_SIGNALS";
    public static final String BASIS_HELIX = "HELIX_SAID";

    /**
     * Weights of the ranking score (a weighted mean over the signals that were available). They order candidates;
     * they decide no kind — the rules above do.
     */
    private static final Map<String, Double> WEIGHTS = Map.of(
            "lexical", 0.30, "semantic", 0.20, "helix", 0.20, "sharedExperiences", 0.10,
            "sharedPatterns", 0.10, "personaOverlap", 0.05, "sameArea", 0.05);

    private PainAssociationScorer() {
    }

    /**
     * @param kind       the kind proposed, or null when nothing holds
     * @param reversed   true when the association runs candidate → source (the candidate may be a symptom of the
     *                   source)
     * @param score      the ranking score in [0,1]
     * @param signals    each signal's value; {@code unavailable} lists those not compared
     * @param evidence   refs the association stands on (ENR-, SUG-, EXP-, TXP-)
     * @param basis      {@link #BASIS_HELIX} when Helix's words decided the kind, else {@link #BASIS_SIGNALS}
     * @param method     the method that scored it
     */
    public record Assessment(PainAssociationKind kind, boolean reversed, double score, Map<String, Object> signals,
                             List<String> evidence, String basis, String method) {
    }

    /**
     * @param semantic the cosine between the two statements' embeddings, or null when the semantic signal is off
     */
    public static Assessment assess(PainFacts source, PainFacts candidate, Double semantic,
                                    PainAssociationProperties t) {
        var signals = new LinkedHashMap<String, Object>();
        var unavailable = new ArrayList<String>();
        var evidence = new LinkedHashSet<String>();

        var jaccard = TextSimilarity.jaccard(source.statement(), candidate.statement());
        var trigram = trigramDice(source.statement(), candidate.statement());
        var lexical = Math.max(jaccard, trigram);
        signals.put("tokenJaccard", round(jaccard));
        signals.put("trigramDice", round(trigram));
        signals.put("lexical", round(lexical));
        if (semantic != null) {
            signals.put("semantic", round(semantic));
        } else {
            unavailable.add("semantic");
        }
        var sameArea = source.areaCode() != null && source.areaCode().equalsIgnoreCase(candidate.areaCode());
        signals.put("sameArea", sameArea);
        Double persona = null;
        if (source.personas().isEmpty() || candidate.personas().isEmpty()) {
            unavailable.add("personaOverlap");
        } else {
            persona = jaccardOf(source.personas(), candidate.personas());
            signals.put("personaOverlap", round(persona));
        }
        var sharedExperiences = intersection(source.experiences(), candidate.experiences());
        if (source.experiences().isEmpty() || candidate.experiences().isEmpty()) {
            unavailable.add("sharedExperiences");
        } else {
            signals.put("sharedExperiences", sharedExperiences);
            evidence.addAll(sharedExperiences);
        }
        var sharedPatterns = intersection(source.patterns(), candidate.patterns());
        if (source.patterns().isEmpty() || candidate.patterns().isEmpty()) {
            unavailable.add("sharedPatterns");
        } else {
            signals.put("sharedPatterns", sharedPatterns);
            evidence.addAll(sharedPatterns);
        }

        // Helix's words about either pain, matched against the other's statement.
        var similar = HelixMatch.NONE;
        var symptom = HelixMatch.NONE;
        var symptomReversed = false;
        if (source.helix().isEmpty() && candidate.helix().isEmpty()) {
            unavailable.add("helix");
        } else {
            similar = best(source.helix(), candidate, PainFacts.HelixWords.SIMILAR)
                    .max(best(candidate.helix(), source, PainFacts.HelixWords.SIMILAR));
            var forward = best(source.helix(), candidate, PainFacts.HelixWords.MAY_BE_SYMPTOM_OF);
            var backward = best(candidate.helix(), source, PainFacts.HelixWords.MAY_BE_SYMPTOM_OF);
            symptomReversed = backward.value() > forward.value();
            symptom = symptomReversed ? backward : forward;
            signals.put("helixSimilar", round(similar.value()));
            signals.put("helixSymptom", round(symptom.value()));
        }
        signals.put("unavailable", List.copyOf(unavailable));

        var helixSimilarHolds = similar.value() >= t.helixMatch();
        var helixSymptomHolds = symptom.value() >= t.helixMatch();
        var semanticOn = semantic != null;
        var strongText = lexical >= t.sameCoreText() || (semanticOn && semantic >= t.semanticSameCore())
                || helixSimilarHolds;
        var relatedText = lexical >= t.relatedText() || (semanticOn && semantic >= t.semanticRelated())
                || helixSimilarHolds;
        var structural = !sharedExperiences.isEmpty() || !sharedPatterns.isEmpty();
        var corroborated = structural || (persona != null && persona > 0);

        PainAssociationKind kind;
        var basis = BASIS_SIGNALS;
        var reversed = false;
        if (helixSymptomHolds) {
            kind = PainAssociationKind.MAY_BE_SYMPTOM_OF;
            basis = BASIS_HELIX;
            reversed = symptomReversed;
            evidence.addAll(symptom.refs());
        } else if (sameArea && strongText && corroborated) {
            kind = PainAssociationKind.POSSIBLE_SAME_CORE_PAIN;
            if (helixSimilarHolds && lexical < t.sameCoreText()
                    && !(semanticOn && semantic >= t.semanticSameCore())) {
                basis = BASIS_HELIX;
            }
        } else if (structural) {
            kind = PainAssociationKind.STRUCTURALLY_SIMILAR;
        } else if (relatedText) {
            kind = PainAssociationKind.SEMANTICALLY_RELATED;
            if (helixSimilarHolds && lexical < t.relatedText()
                    && !(semanticOn && semantic >= t.semanticRelated())) {
                basis = BASIS_HELIX;
            }
        } else {
            kind = null;
        }
        if (helixSimilarHolds) {
            evidence.addAll(similar.refs());
        }

        var values = new LinkedHashMap<String, Double>();
        values.put("lexical", lexical);
        if (semanticOn) {
            values.put("semantic", Math.max(0.0, semantic));
        }
        if (!unavailable.contains("helix")) {
            values.put("helix", Math.max(similar.value(), symptom.value()));
        }
        if (!unavailable.contains("sharedExperiences")) {
            values.put("sharedExperiences", sharedExperiences.isEmpty() ? 0.0 : 1.0);
        }
        if (!unavailable.contains("sharedPatterns")) {
            values.put("sharedPatterns", sharedPatterns.isEmpty() ? 0.0 : 1.0);
        }
        if (persona != null) {
            values.put("personaOverlap", persona);
        }
        values.put("sameArea", sameArea ? 1.0 : 0.0);
        return new Assessment(kind, reversed, round(weightedMean(values)), signals, List.copyOf(evidence), basis,
                semanticOn ? METHOD_SEMANTIC_LEXICAL_STRUCTURAL : METHOD_LEXICAL_STRUCTURAL);
    }

    /** The lexical signal alone: the larger of token Jaccard and trigram Dice. The service's cheap prefilter. */
    public static double lexical(String left, String right) {
        return Math.max(TextSimilarity.jaccard(left, right), trigramDice(left, right));
    }

    /**
     * Dice overlap of character trigrams of the folded significant tokens, each token padded so its start and end
     * count ("^dr", "dri", … "er$"). Zero when either side has none.
     */
    public static double trigramDice(String left, String right) {
        var a = trigrams(left);
        var b = trigrams(right);
        if (a.isEmpty() || b.isEmpty()) {
            return 0.0;
        }
        var shared = new HashSet<>(a);
        shared.retainAll(b);
        return 2.0 * shared.size() / (a.size() + b.size());
    }

    static Set<String> trigrams(String text) {
        var out = new HashSet<String>();
        for (var token : TextSimilarity.significantTokens(text)) {
            var padded = "^" + token + "$";
            var points = padded.codePoints().toArray();
            for (var i = 0; i + 3 <= points.length; i++) {
                out.add(new String(points, i, 3));
            }
        }
        return out;
    }

    /** The cosine of two vectors; 0 when either is empty or zero. */
    public static double cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) {
            return 0.0;
        }
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (var i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return na == 0 || nb == 0 ? 0.0 : dot / (Math.sqrt(na) * Math.sqrt(nb));
    }

    private record HelixMatch(double value, List<String> refs) {
        static final HelixMatch NONE = new HelixMatch(0.0, List.of());

        HelixMatch max(HelixMatch other) {
            return other.value > value ? other : this;
        }
    }

    /** The best match of a pain's Helix words of one kind against the other pain. */
    private static HelixMatch best(List<PainFacts.HelixWords> words, PainFacts other, String kind) {
        var best = HelixMatch.NONE;
        for (var w : words) {
            if (!kind.equals(w.kind())) {
                continue;
            }
            var value = other.ref() != null && other.ref().equals(w.relatedPainRef()) ? 1.0
                    : lexical(w.text(), other.statement());
            if (value > best.value()) {
                var refs = new ArrayList<String>();
                if (w.sourceRef() != null) {
                    refs.add(w.sourceRef());
                }
                if (w.suggestionRef() != null) {
                    refs.add(w.suggestionRef());
                }
                best = new HelixMatch(value, refs);
            }
        }
        return best;
    }

    private static double weightedMean(Map<String, Double> values) {
        var weighted = 0.0;
        var applicable = 0.0;
        for (var e : values.entrySet()) {
            var w = WEIGHTS.getOrDefault(e.getKey(), 0.0);
            weighted += w * e.getValue();
            applicable += w;
        }
        return applicable == 0 ? 0.0 : weighted / applicable;
    }

    private static List<String> intersection(Collection<String> a, Collection<String> b) {
        var out = new ArrayList<String>();
        for (var x : a) {
            if (b.contains(x)) {
                out.add(x);
            }
        }
        out.sort(null);
        return out;
    }

    private static double jaccardOf(Set<String> a, Set<String> b) {
        var shared = new HashSet<>(a);
        shared.retainAll(b);
        var union = new HashSet<>(a);
        union.addAll(b);
        return union.isEmpty() ? 0.0 : (double) shared.size() / union.size();
    }

    private static double round(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
