package com.isc.edrak;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.data.neo4j.autoconfigure.DataNeo4jAutoConfiguration;
import org.springframework.boot.data.neo4j.autoconfigure.DataNeo4jReactiveAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Spring Data Neo4j's data layer is excluded deliberately.
 *
 * <p>Edrak needs the driver, not the object-graph mapping: the graph is a
 * projection whose shape sections 10.1 and 10.2 dictate, not a second domain
 * model (ADR-009). Leaving the data layer in adds a second
 * {@code PlatformTransactionManager} beside JPA's, and {@code @Transactional}
 * then binds to whichever wins — which is how canonical writes ended up in a
 * Neo4j transaction that silently rolled them back.
 */
@SpringBootApplication(exclude = {
        DataNeo4jAutoConfiguration.class,
        DataNeo4jReactiveAutoConfiguration.class})
@ConfigurationPropertiesScan
@EnableScheduling
public class EdrakApplication {

    public static void main(String[] args) {
        SpringApplication.run(EdrakApplication.class, args);
    }
}
