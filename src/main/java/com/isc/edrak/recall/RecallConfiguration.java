package com.isc.edrak.recall;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Selects the intent interpreter (section 2: model and provider independence).
 *
 * <p>The deterministic interpreter is the default and steps aside the moment a
 * model-backed one is declared. Nothing else in the engine changes when it does.
 */
@Configuration
public class RecallConfiguration {

    @Bean
    @ConditionalOnMissingBean(IntentInterpreter.class)
    IntentInterpreter keywordIntentInterpreter(Clock clock) {
        return new KeywordIntentInterpreter(clock);
    }
}
