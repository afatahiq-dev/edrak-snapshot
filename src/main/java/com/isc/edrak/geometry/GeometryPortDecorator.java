package com.isc.edrak.geometry;

import com.isc.edrak.semantic.EmbeddingModel;
import com.isc.edrak.semantic.SemanticIndex;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * Puts the recorders around the two ports, and nowhere else.
 *
 * <p>This is the whole wiring of capture, and it is deliberately the only
 * place production beans are touched. Nothing in {@code recall},
 * {@code semantic} or {@code console} mentions this package or knows the
 * decorators exist: they ask for an {@code EmbeddingModel} and a
 * {@code SemanticIndex} exactly as they always have, and receive what this
 * post-processor hands them.
 *
 * <p>The post-processor itself is declared inside
 * {@link GeometryConfiguration}, which is conditional. With the switch off it
 * is never registered, so the ports are never wrapped and every caller holds
 * the same object it held before this feature existed. That is what AC-11's
 * "without changing production cognition" is worth asserting on: not a branch
 * taken at runtime, but an object that is not there.
 */
final class GeometryPortDecorator implements BeanPostProcessor {

    private final ObjectProvider<GeometryRecorder> recorder;

    GeometryPortDecorator(ObjectProvider<GeometryRecorder> recorder) {
        this.recorder = recorder;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof RecordingEmbeddingModel || bean instanceof RecordingSemanticIndex) {
            return bean;
        }
        if (bean instanceof EmbeddingModel model) {
            return new RecordingEmbeddingModel(model, recorder.getObject());
        }
        if (bean instanceof SemanticIndex index) {
            return new RecordingSemanticIndex(index, recorder.getObject());
        }
        return bean;
    }
}
