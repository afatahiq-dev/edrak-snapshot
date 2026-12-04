package com.isc.edrak.recall;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Ranking weights (specification section 11.1).
 *
 * <p>Section 11.1 opens with the rule that matters: "Do not use one opaque
 * score to override hard governance rules. First apply hard gates. Then rank
 * surviving candidates." Everything here applies only to candidates that have
 * already passed authorization, lifecycle and temporal gates. No weight can
 * promote something the caller may not see, and setting them all to zero would
 * change the order of results and nothing else.
 *
 * <p>A weight that is not configured takes its default; a weight configured as
 * zero is zero. They used to be primitives defaulted whenever they were
 * {@code <= 0}, which made "unset" and "switched off" the same thing: setting
 * {@code graph-relevance: 0} quietly gave the graph 0.10, and the check that
 * skips the graph arm when its weight is zero could never be true. A negative
 * weight is refused rather than guessed at.
 *
 * <p>They are configuration because the right balance is a knowledge-engineering
 * judgement that will change with the corpus, and because it must be adjustable
 * without a release.
 *
 * @param semanticRelevance   vector similarity from Qdrant
 * @param lexicalRelevance    PostgreSQL text rank; the one that finds a policy
 *                            number an embedding would miss
 * @param domainRelevance     overlap with the domains the question is about
 * @param authorityPreference the authority level of the validating function
 * @param recency             newer effective dates, "where semantically
 *                            appropriate" — deliberately small, because a
 *                            long-standing rule is not worse for being old
 * @param evidenceQuality     how well grounded the claim is in source spans
 * @param graphRelevance      reached through a relationship in the graph; zero
 *                            skips the graph arm altogether
 * @param experienceSimilarity reserved for M7
 */
@ConfigurationProperties(prefix = "edrak.recall.ranking")
public record RankingProperties(
        Double semanticRelevance,
        Double lexicalRelevance,
        Double domainRelevance,
        Double authorityPreference,
        Double recency,
        Double evidenceQuality,
        Double graphRelevance,
        Double experienceSimilarity,
        Double answerabilityFloor) {

    public RankingProperties {
        semanticRelevance = weight("semantic-relevance", semanticRelevance, 0.40);
        lexicalRelevance = weight("lexical-relevance", lexicalRelevance, 0.25);
        domainRelevance = weight("domain-relevance", domainRelevance, 0.10);
        authorityPreference = weight("authority-preference", authorityPreference, 0.15);
        recency = weight("recency", recency, 0.05);
        evidenceQuality = weight("evidence-quality", evidenceQuality, 0.05);
        // The graph exists from M6, so this now carries weight. Modest on
        // purpose: a relationship says two claims are connected, not that the
        // neighbour answers the question that found its neighbour.
        graphRelevance = weight("graph-relevance", graphRelevance, 0.10);
        experienceSimilarity = weight("experience-similarity", experienceSimilarity, 0.0);
        // TEMPORARY CALIBRATED BOOTSTRAP - not an architectural truth.
        //
        // The share of the question's own terms that the best candidate must
        // meet before recall will call itself an answer. Chosen from
        // measurement rather than from a round number: against the seeded
        // corpus, questions the enterprise can answer cover 0.67 and 0.375 of
        // their terms, while a question it holds nothing on ("merchant delivery
        // SLA and cold chain temperature rules") covers 0.10 on the strength of
        // the single word "merchant". A floor of 0.20 sits in that gap with
        // room on both sides.
        //
        // It is calibrated against five rules and a hashing embedder, which is
        // the smallest corpus this decision will ever be made on. The architect
        // ruling of 2026-09-11 approves it only until a real semantic model is
        // installed, at which point a substantially larger labelled
        // answerability corpus must be built and the boundary recalibrated
        // against lexical coverage AND semantic relevance together. Do not
        // treat this number as settled, and do not tune it during an evaluation
        // to improve a result - that is the goalpost-moving the directive
        // forbids. Override it with edrak.recall.ranking.answerability-floor.
        //
        // 2026-10-12, owner direction after the real-model install
        // (openai/text-embedding-3-large via OpenRouter on EdrakDev): under a
        // real model, answerability is now decided by a corpus-relative
        // semantic floor (semantic-floor/1, see AnswerabilityMeasure), not by
        // two-sigma contrast, which had answered "what is the canteen menu on
        // fridays" at a cosine of 0.093. This number is NOT changed. It still
        // decides under the hashing placeholder and for a semantic pool too
        // small for statistics, exactly as before, and it now also decides
        // under a real model when the corpus background cannot be measured
        // (the cosine is then set aside rather than compared with a constant).
        // The recalibration against a labelled corpus that the ruling above
        // asks for is still owed.
        //
        // Unlike the weights, a floor of zero is not honoured: it would call any
        // reachable object an answer, which is the failure the floor exists to
        // prevent. Zero or less falls back to the bootstrap value.
        answerabilityFloor = answerabilityFloor == null || answerabilityFloor <= 0.0 ? 0.20 : answerabilityFloor;
    }

    private static double weight(String name, Double configured, double fallback) {
        if (configured == null) {
            return fallback;
        }
        if (configured < 0.0 || configured.isNaN()) {
            throw new IllegalArgumentException(
                    "edrak.recall.ranking." + name + " must be zero or more, not " + configured);
        }
        return configured;
    }
}
