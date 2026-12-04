package com.isc.edrak.directed;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * The directed session's tunable numbers (ADR-055, ADR-056). The enforcement counts of
 * EOC-001 art. 14 (three breaches warn, five suspend) and the drift rules of
 * BAIP-001 §8.2 (three out of scope running, ten turns without progress) are
 * governed text and are not here.
 *
 * @param guardBudget         the deterministic guard's budget per turn (§9.4, 300 ms). A verdict over it is
 *                            counted and logged; nothing waits for the guard longer than it takes
 * @param offlineReflectAfter how long without a line from the agent before the next directive is REFLECT (§9.5)
 * @param mediaGapPauseAfter  a reported media gap longer than this pauses the session (§10.2)
 * @param thinAnswerWords     an expert answer with fewer words than this is thin, and is probed once (§7.3 PROBE)
 * @param holdAfter           D-5: when no directive has started this long after the expert's final utterance
 *                            was received, a deterministic HOLD is sent (0.8 s)
 * @param fallbackAfter       D-5: when the composed directive is not complete this long after it, the agenda
 *                            step's deterministic directive is sent and the model's answer is abandoned (6.0 s, D-5)
 * @param composer            the conversation model as the directive's author (ADR-056)
 * @param requireCertification ADR-058: a directed session opens only for an agent holding a signed, unrevoked
 *                            certification for the current BAIP version and EOC major. True unless set; the local
 *                            and dev profiles set it false so a shared development instance keeps working before an
 *                            agent is certified, and every session opened that way says {@code certified: false}
 */
@ConfigurationProperties(prefix = "edrak.directed")
public record DirectedProperties(Duration guardBudget, Duration offlineReflectAfter, Duration mediaGapPauseAfter,
                                 Integer thinAnswerWords, Duration holdAfter, Duration fallbackAfter,
                                 Composer composer, Boolean requireCertification) {

    public DirectedProperties {
        guardBudget = guardBudget == null ? Duration.ofMillis(300) : guardBudget;
        offlineReflectAfter = offlineReflectAfter == null ? Duration.ofSeconds(30) : offlineReflectAfter;
        mediaGapPauseAfter = mediaGapPauseAfter == null ? Duration.ofMinutes(2) : mediaGapPauseAfter;
        thinAnswerWords = thinAnswerWords == null || thinAnswerWords < 1 ? 5 : thinAnswerWords;
        fallbackAfter = fallbackAfter == null || fallbackAfter.isNegative() || fallbackAfter.isZero()
                ? Duration.ofSeconds(6) : fallbackAfter;
        holdAfter = holdAfter == null || holdAfter.isNegative() ? Duration.ofMillis(800) : holdAfter;
        if (holdAfter.compareTo(fallbackAfter) >= 0) {
            // A HOLD after the fallback would never be sent; the fallback is the next move.
            holdAfter = fallbackAfter;
        }
        composer = composer == null ? new Composer(null, null, null, null) : composer;
        requireCertification = requireCertification == null || requireCertification;
    }

    /**
     * @param enabled   whether the conversation model composes agenda directives; inert without a configured model
     * @param threads   the model calls that may run at once; one more is refused at once and the fallback is sent
     * @param queue     how many may wait for a thread; past it, the same
     * @param maxTokens the ceiling on one directive's answer
     */
    public record Composer(Boolean enabled, Integer threads, Integer queue, Integer maxTokens) {

        public Composer {
            enabled = enabled == null || enabled;
            threads = threads == null || threads < 1 ? 4 : threads;
            queue = queue == null || queue < 0 ? 16 : queue;
            maxTokens = maxTokens == null || maxTokens < 200 ? 700 : maxTokens;
        }
    }
}
