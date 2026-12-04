package com.isc.edrak.geometry;

import com.isc.edrak.semantic.EmbeddingModel;
import com.isc.edrak.semantic.QdrantProperties;
import com.isc.edrak.semantic.SemanticIndex;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;

/**
 * The whole of the geometry feature's existence.
 *
 * <p>Read this class as the answer to AC-11. Every bean the feature has is
 * declared here, and the one class that is component-scanned — the export
 * controller, which Spring MVC will only map if it is — carries the same
 * condition itself. This class is conditional on
 * {@code edrak.geometry.enabled=true} with no {@code matchIfMissing}. So with
 * the switch off:
 *
 * <ul>
 *   <li>no recorder, no writer, no thread and no queue are created;</li>
 *   <li>the post-processor that wraps the ports is never registered, so
 *       {@code RecallEngine}, {@code SemanticSearchService} and
 *       {@code ExperienceRecallService} are injected with the very same
 *       {@code EmbeddingModel} and {@code SemanticIndex} objects they were
 *       injected with before this package existed;</li>
 *   <li>no filter is registered, so no thread-local is set or cleared on any
 *       request;</li>
 *   <li>the endpoints are not mapped.</li>
 * </ul>
 *
 * <p>The claim is therefore not "the flag is checked in the right places". It
 * is that there is nothing to check: the recall path holds no reference to
 * anything in this package, and no class outside this package names it. Two
 * tests hold that down — one asserts the context has no geometry bean and that
 * the ports are the undecorated objects, the other reads the source tree and
 * fails if any production class outside this package imports it.
 *
 * <p>With the switch on, capture is still a decorator and a background writer:
 * the vectors are the model's own, the candidates are the index's own, and
 * nothing is re-ranked, re-normalised or re-embedded on the way past. The
 * perception is frozen (ADR-043, A1) and this feature reads its identity
 * without touching it.
 */
@Configuration
@ConditionalOnProperty(prefix = "edrak.geometry", name = "enabled", havingValue = "true")
public class GeometryConfiguration {

    private static final Logger log = LoggerFactory.getLogger(GeometryConfiguration.class);

    @Bean
    GeometryProperties geometryProperties(Environment environment) {
        var properties = GeometryProperties.bind(environment);
        log.warn("Geometry capture is ON (edrak.geometry.enabled). Every semantic query's full "
                + "vector and retrieval evidence is written to semantic_geometry_capture, text "
                + "{}. This is INTERNAL business content under the retention register, and the "
                + "export is behind the validate scope. Recall itself is unchanged: the ports "
                + "are observed, never altered.",
                properties.textRecorded() ? "included" : "digested only");
        return properties;
    }

    @Bean
    GeometryCaptureWriter geometryCaptureWriter(JdbcTemplate jdbc,
                                                PlatformTransactionManager transactions,
                                                GeometryProperties properties) {
        var template = new TransactionTemplate(transactions);
        // Its own transaction on its own thread. Recall's is read-only and
        // must stay that way; borrowing it would either fail the write or,
        // worse, make a conversation wait on one.
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return new GeometryCaptureWriter(jdbc, template, properties);
    }

    @Bean
    GeometryRecorder geometryRecorder(GeometryProperties properties, QdrantProperties qdrant,
                                      GeometryCaptureWriter writer, Clock clock) {
        return new GeometryRecorder(properties, qdrant, writer, clock);
    }

    /**
     * Static, because a {@code BeanPostProcessor} has to be instantiated before
     * the beans it processes. The recorder arrives as an {@code ObjectProvider}
     * so that requiring it here does not drag the datasource into existence
     * ahead of the post-processor infrastructure.
     */
    @Bean
    static GeometryPortDecorator geometryPortDecorator(ObjectProvider<GeometryRecorder> recorder) {
        return new GeometryPortDecorator(recorder);
    }

    /**
     * Last in the chain: the calling agent's identity is one rung of the
     * attribution ladder and does not exist until Spring Security has read the
     * token.
     */
    @Bean
    FilterRegistrationBean<GeometryTurnFilter> geometryTurnFilter(GeometryRecorder recorder) {
        var registration = new FilterRegistrationBean<>(new GeometryTurnFilter(recorder));
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.LOWEST_PRECEDENCE);
        return registration;
    }

    @Bean
    GeometryExportService geometryExportService(JdbcTemplate jdbc, ObjectMapper json,
                                                GeometryProperties properties) {
        return new GeometryExportService(jdbc, json, properties);
    }

    /**
     * The runner takes the ports as everyone else does, so it receives the
     * recording decorators and a probe is measured through exactly the path a
     * conversation is.
     */
    @Bean
    GeometryProbeRunner geometryProbeRunner(EmbeddingModel embeddingModel,
                                            SemanticIndex semanticIndex,
                                            GeometryRecorder recorder,
                                            GeometryProperties properties,
                                            Clock clock) {
        return new GeometryProbeRunner(embeddingModel, semanticIndex, recorder, properties, clock);
    }
}
