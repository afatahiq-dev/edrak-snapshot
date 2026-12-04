package com.isc.edrak.challenge;

import com.isc.edrak.challenge.EvidenceStance.Stance;

import java.util.List;

/**
 * Judges whether records support, contradict or say nothing decisive about a hypothesis (ADR-102 part B). Whatever
 * it answers is recorded ADVISORY: it decides nothing until a person with authority over the area validates it.
 * Never throws: a judge that cannot answer says so ({@link Outcome}), and nothing is recorded.
 */
public interface EvidenceJudge {

    /** The version of the instruction and the answer's shape, kept in each stance's provenance. */
    String PROMPT_VERSION = "evidence-stance/1";

    /** The hypothesis the pain version states. */
    String PAIN = "PAIN";
    /** The hypothesis the suggestion states. */
    String SUGGESTION = "SUGGESTION";

    /**
     * One hypothesis, as shown.
     *
     * @param key     {@link #PAIN} or {@link #SUGGESTION}: what the answer names it by
     * @param ref     {@code PAIN-…@n} or {@code SUG-…}
     * @param kind    PAIN, CHALLENGE or ALTERNATIVE
     * @param text    the pain's statement, or Helix's words
     * @param because Helix's reason, for a suggestion; null otherwise
     */
    record Hypothesis(String key, String ref, String kind, String text, String because) {
    }

    /** One record, as shown: its confirmed version's title and the first characters of its content. */
    record Shown(String ref, long version, String title, String content) {
    }

    /** What the judge is asked: hypotheses and records, all within the ceiling, nothing about any person. */
    record Ask(String assessmentRef, String areaCode, List<Hypothesis> hypotheses, List<Shown> records) {
    }

    /** One judgement: the record, the hypothesis key, the stance, its reason and the judge's confidence. */
    record Judged(String record, String toward, Stance stance, StanceReason reason, double confidence) {
    }

    /** What happened when the judge was asked. */
    enum Outcome { JUDGED, UNAVAILABLE, TIMEOUT, FAILED, MALFORMED }

    /**
     * @param model the judge, {@code provider/model}; null when none answered
     */
    record Answer(Outcome outcome, String model, String promptVersion, List<Judged> judged) {

        public Answer {
            judged = judged == null ? List.of() : List.copyOf(judged);
        }

        static Answer not(Outcome outcome, String model) {
            return new Answer(outcome, model, PROMPT_VERSION, List.of());
        }
    }

    Answer judge(Ask ask);
}
