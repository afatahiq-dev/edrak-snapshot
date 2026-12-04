package com.isc.edrak.resonance;

import com.isc.edrak.semantic.EmbeddingModel;
import com.isc.edrak.semantic.SemanticIndex;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;

/**
 * The whole of the shadow resonance feature's existence.
 *
 * <p>Conditional on {@code edrak.resonance.enabled=true} with no
 * {@code matchIfMissing}, following the geometry package: with the switch off
 * no probe is created, so {@code InterventionTriggers} — which takes it as an
 * {@code ObjectProvider} — finds nothing and does nothing. Off is absent, not
 * quiet.
 *
 * <p>On, it still decides nothing. It observes, writes a row, and returns.
 */
@Configuration
@ConditionalOnProperty(prefix = "edrak.resonance", name = "enabled", havingValue = "true")
public class ResonanceConfiguration {

    private static final Logger log = LoggerFactory.getLogger(ResonanceConfiguration.class);

    @Bean
    ResonanceProperties resonanceProperties(Environment environment) {
        return ResonanceProperties.from(environment);
    }

    @Bean
    ResonanceProbe resonanceProbe(EmbeddingModel embeddingModel, SemanticIndex index, JdbcTemplate jdbc,
                                  ResonanceProperties properties, Clock clock) {
        log.info("Shadow resonance is ON: the geometric field is measured beside every previous-experience "
                + "retrieval and written to resonance_observation. It changes no result — production ranking, "
                + "thresholds and interventions are exactly what they would be with this off.");
        return new ResonanceProbe(embeddingModel, index, jdbc, properties, clock);
    }
}
