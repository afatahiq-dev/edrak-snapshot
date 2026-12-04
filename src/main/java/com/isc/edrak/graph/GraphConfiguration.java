package com.isc.edrak.graph;

import org.neo4j.driver.Driver;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Selects the graph implementation.
 *
 * <p>Two beans under opposite values of one property, so exactly one always
 * exists and neither depends on bean-definition ordering — the same shape the
 * semantic index uses, and for the same reason: {@code @ConditionalOnBean}
 * outside auto-configuration is decided by ordering.
 */
@Configuration
public class GraphConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "edrak.graph", name = "enabled", havingValue = "true",
            matchIfMissing = true)
    CognitiveGraph neo4jCognitiveGraph(Driver driver, GraphProperties properties) {
        return new Neo4jCognitiveGraph(driver, properties);
    }

    @Bean
    @ConditionalOnProperty(prefix = "edrak.graph", name = "enabled", havingValue = "false")
    CognitiveGraph disabledCognitiveGraph() {
        return new DisabledCognitiveGraph();
    }
}
