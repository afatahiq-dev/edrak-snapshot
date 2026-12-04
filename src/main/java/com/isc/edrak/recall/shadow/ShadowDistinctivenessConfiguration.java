package com.isc.edrak.recall.shadow;

import com.isc.edrak.semantic.SemanticBackground;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * The whole of the shadow distinctiveness measurement's existence
 * (Architecture ruling R-A4-02, 2026-10-02).
 *
 * <p>Conditional on {@code edrak.recall.shadow-distinctiveness.enabled=true}
 * with no {@code matchIfMissing}, following the resonance package: with the
 * switch off <strong>no probe is created</strong>, so
 * {@code RecallEngine} — which takes the probe as an {@code ObjectProvider} —
 * finds nothing and does nothing. Off is absent, not quiet, and absent is what
 * makes "it cannot have changed the decision" a fact about the wiring rather
 * than a claim about the code.
 *
 * <p>On, it still decides nothing. It observes what answerability already
 * decided, writes one row, and returns.
 */
@Configuration
@ConditionalOnProperty(prefix = "edrak.recall.shadow-distinctiveness", name = "enabled",
        havingValue = "true")
public class ShadowDistinctivenessConfiguration {

    private static final Logger log =
            LoggerFactory.getLogger(ShadowDistinctivenessConfiguration.class);

    @Bean
    ShadowDistinctivenessProbe shadowDistinctivenessProbe(SemanticBackground background,
                                                          ShadowDistinctivenessRepository repository,
                                                          Clock clock) {
        log.info("Shadow semantic distinctiveness is ON: every answerability decision is measured a "
                + "second way — the best candidate's cosine against the KNOWLEDGE plane's own "
                + "pairwise background — and both statements are written to "
                + "shadow_distinctiveness_observation. It changes no decision: ANSWERED and "
                + "INSUFFICIENT_KNOWLEDGE are exactly what they would be with this off, decided by "
                + "the live answerability measure alone. Nothing measured here reaches a caller.");
        return new ShadowDistinctivenessProbe(background, repository, clock);
    }
}
