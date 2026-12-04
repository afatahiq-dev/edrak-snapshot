package com.isc.edrak.ingestion;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Selects the extraction adapter (specification section 2: model and provider
 * independence).
 *
 * <p>The deterministic extractor is the default and steps aside the moment any
 * other {@link CognitiveExtractor} bean exists — an LLM-backed adapter is added
 * by declaring it, with no change here or anywhere in the pipeline.
 *
 * <p>An auto-configuration, not a scanned {@code @Configuration}, and the C1
 * programme's "verify rather than assume" is why: as a scanned configuration
 * this class was processed in scan order, so
 * {@link ConditionalOnMissingBean} was evaluated before a candidate declared
 * elsewhere existed and both extractors ended up registered — the pipeline
 * refused to start on "expected single matching bean but found 2". Spring
 * processes auto-configurations after every user configuration, which is the
 * ordering the condition needs to mean what it says.
 */
@AutoConfiguration
public class ExtractionConfiguration {

    @Bean
    @ConditionalOnMissingBean(CognitiveExtractor.class)
    CognitiveExtractor ruleBasedCognitiveExtractor() {
        return new RuleBasedCognitiveExtractor();
    }
}
