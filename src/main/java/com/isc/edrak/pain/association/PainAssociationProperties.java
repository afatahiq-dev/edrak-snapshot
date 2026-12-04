package com.isc.edrak.pain.association;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Pain-to-pain association ({@link PainAssociations}; V176). Configuration, not governed: every threshold below is a
 * discovery threshold that decides which PROPOSED association a person is shown, never a decision about a pain.
 *
 * <p>The thresholds' defaults are the values calibrated on the labeled set
 * ({@code src/test/resources/evaluation/pain-association-set.json}, {@code PainAssociationEvaluationTest}, written up in
 * {@code docs/evaluation/pain-association-evaluation.md}). They are in-sample values from a small synthetic set, not
 * universal constants; recalibrate on real pairs before relying on them.
 *
 * @param enabled       whether associations are proposed at all ({@code EDRAK_PAIN_ASSOCIATION_ENABLED}, default
 *                      false: nothing changes on deploy)
 * @param semantic      the semantic signal (embedding cosine, in memory); off by default — see {@link Semantic}
 * @param candidates    at most this many candidates are scored per pain after the lexical prefilter (default 200)
 * @param keep          at most this many associations are proposed per pain version (default 5)
 * @param relatedText   lexical similarity (max of token Jaccard and character-trigram Dice) at or above which the
 *                      words are related
 * @param sameCoreText  lexical similarity at or above which the words are strong enough to suggest the same core
 *                      pain, when same area and structurally corroborated
 * @param helixMatch    lexical similarity at or above which Helix's words about a pain are taken to name a candidate
 * @param semanticRelated  embedding cosine at or above which the meaning is related (only with semantic on)
 * @param semanticSameCore embedding cosine at or above which the meaning is strong enough for POSSIBLE_SAME_CORE_PAIN
 *                      (only with semantic on, and with the same corroboration)
 */
@ConfigurationProperties(prefix = "edrak.pain.association")
public record PainAssociationProperties(Boolean enabled, Semantic semantic, Integer candidates, Integer keep,
                                        Double relatedText, Double sameCoreText, Double helixMatch,
                                        Double semanticRelated, Double semanticSameCore) {

    /**
     * Calibrated on the labeled set (see the class comment), in-sample: the grid point with the fewest
     * POSSIBLE_SAME_CORE_PAIN on different-core pairs, then the best pair F1, then the best kind accuracy.
     */
    public static final double DEFAULT_RELATED_TEXT = 0.35;
    public static final double DEFAULT_SAME_CORE_TEXT = 0.70;
    public static final double DEFAULT_HELIX_MATCH = 0.45;
    /**
     * Calibrated the same way with the hashing embedder (character bigrams, not a semantic model) — the only one
     * available when this was written. Meaningless for bge-m3 or any real model: recalibrate with that model before
     * the semantic switch is turned on.
     */
    public static final double DEFAULT_SEMANTIC_RELATED = 0.50;
    public static final double DEFAULT_SEMANTIC_SAME_CORE = 0.80;

    public PainAssociationProperties {
        enabled = Boolean.TRUE.equals(enabled);
        semantic = semantic == null ? new Semantic(false) : semantic;
        candidates = candidates == null || candidates < 1 ? 200 : candidates;
        keep = keep == null || keep < 1 ? 5 : keep;
        relatedText = relatedText == null ? DEFAULT_RELATED_TEXT : relatedText;
        sameCoreText = sameCoreText == null ? DEFAULT_SAME_CORE_TEXT : sameCoreText;
        helixMatch = helixMatch == null ? DEFAULT_HELIX_MATCH : helixMatch;
        semanticRelated = semanticRelated == null ? DEFAULT_SEMANTIC_RELATED : semanticRelated;
        semanticSameCore = semanticSameCore == null ? DEFAULT_SEMANTIC_SAME_CORE : semanticSameCore;
    }

    /** Everything at its default: off. */
    public static PainAssociationProperties defaults() {
        return new PainAssociationProperties(null, null, null, null, null, null, null, null, null);
    }

    /** The same settings with other text thresholds (the evaluation's calibration sweep). */
    public PainAssociationProperties withText(double related, double sameCore, double helix) {
        return new PainAssociationProperties(enabled, semantic, candidates, keep, related, sameCore, helix,
                semanticRelated, semanticSameCore);
    }

    /**
     * The semantic signal. Ruling M(c) (ADR-046 amendment 1): "no semantic projection or index of pains until O1
     * qualifies one. Pains are never embedded". With this on, the source pain and its prefiltered candidates are
     * embedded in memory at association time through the configured {@code EmbeddingModel}, compared by cosine, and
     * the vectors discarded: nothing is stored, indexed or projected. That is still embedding a pain, so this stays
     * false until the owner lifts ruling M(c) on the evaluation's evidence
     * ({@code docs/evaluation/pain-association-evaluation.md} is that evidence).
     *
     * @param enabled {@code EDRAK_PAIN_ASSOCIATION_SEMANTIC_ENABLED}, default false
     */
    public record Semantic(Boolean enabled) {

        public Semantic {
            enabled = Boolean.TRUE.equals(enabled);
        }
    }
}
