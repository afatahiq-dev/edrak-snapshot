package com.isc.edrak.recall;

import com.isc.edrak.knowledge.KnowledgeVersion;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A candidate that survived the gates, with the factors behind its position.
 *
 * <p>The per-factor breakdown is kept rather than collapsed into one number,
 * because "why did this rank first?" is a question an operator tuning weights
 * and a reviewer questioning an answer both need to be able to ask. Section 8's
 * Constitution principle "Explain and Preserve Trust" applies to Edrak's own
 * behaviour as much as to the experiences it remembers.
 */
public final class ScoredCandidate {

    private final KnowledgeVersion version;
    private final Map<String, Double> factors = new LinkedHashMap<>();
    private double score;

    public ScoredCandidate(KnowledgeVersion version) {
        this.version = version;
    }

    public void addFactor(String name, double contribution) {
        if (contribution != 0.0) {
            factors.merge(name, contribution, Double::sum);
            score += contribution;
        }
    }

    public KnowledgeVersion version() {
        return version;
    }

    public double score() {
        return score;
    }

    public Map<String, Double> factors() {
        return Map.copyOf(factors);
    }
}
