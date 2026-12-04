package com.isc.edrak.session.semantic;

import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.isc.edrak.ingestion.candidate.AnthropicCompletionProvider;
import com.isc.edrak.ingestion.candidate.ExtractorProperties;
import com.isc.edrak.session.intervention.InterventionService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.util.ArrayList;
import java.util.function.Supplier;

/**
 * Phase 2 wiring, dark. {@code edrak.session.semantic.qualification-pin}
 * names the SHA-256 of the signed WP3 contract; only a pin that
 * {@link SemanticQualificationPin} admits constructs an evaluator, and the
 * contract on the classpath is an unsigned draft. Setting the property
 * today therefore fails startup with the refusals listed — a deployment
 * cannot drift into semantic interventions by configuration.
 *
 * <p>The pin binds the thresholds; the selection binds the evaluator. The
 * contract is signed before any evaluator runs, so it cannot name the one
 * that passes it — as with C1, where the candidate is chosen afterwards and
 * {@code edrak.ingestion.extractor.selected-by} records the verdict the
 * selection rests on. Beside the pin, therefore, two properties are required:
 * {@code edrak.session.semantic.selected-identity}, the
 * {@code provider:model@hash} Architecture selected after the W3 run, and
 * {@code edrak.session.semantic.selected-by}, the W3 verdict that selection
 * rests on. The evaluator this build constructs must report exactly that
 * identity, or startup fails naming both: a qualification verdict is
 * attributable to one evaluator, and a different provider, model or prompt is
 * a different evaluator that has not qualified. Without the pin none of this
 * is read and nothing is constructed.
 */
@Configuration(proxyBeanMethods = false)
public class SemanticEvaluatorConfiguration {

    static final String PIN_PROPERTY = "edrak.session.semantic.qualification-pin";
    static final String SELECTED_IDENTITY_PROPERTY = "edrak.session.semantic.selected-identity";
    static final String SELECTED_BY_PROPERTY = "edrak.session.semantic.selected-by";

    @Bean
    @ConditionalOnProperty(name = PIN_PROPERTY)
    SemanticEvaluator semanticEvaluator(@Value("${" + PIN_PROPERTY + "}") String pin,
                                        @Value("${" + SELECTED_IDENTITY_PROPERTY + ":}") String selectedIdentity,
                                        @Value("${" + SELECTED_BY_PROPERTY + ":}") String selectedBy,
                                        ExtractorProperties properties) {
        return qualified(SemanticQualificationPin.verify(pin), selectedIdentity, selectedBy, () -> {
            var settings = properties.anthropic();
            if (settings.apiKey() == null) {
                throw new IllegalStateException("The semantic evaluator needs ANTHROPIC_API_KEY.");
            }
            var builder = AnthropicOkHttpClient.builder().apiKey(settings.apiKey()).timeout(settings.timeout()).maxRetries(2);
            if (settings.baseUrl() != null) {
                builder.baseUrl(settings.baseUrl());
            }
            return new LlmSemanticEvaluator(new AnthropicCompletionProvider(builder.build(), settings));
        });
    }

    /**
     * The evaluator {@code build} constructs, only if the contract is admitted,
     * the selection is recorded, and the constructed evaluator is the one
     * selected. Every refusal that can be known before construction is listed
     * together; the identity can only be compared once there is an evaluator.
     */
    static SemanticEvaluator qualified(SemanticQualificationPin.Verdict verdict, String selectedIdentity,
                                       String selectedBy, Supplier<? extends SemanticEvaluator> build) {
        var refusals = new ArrayList<>(verdict.refusals());
        if (selectedIdentity == null || selectedIdentity.isBlank()) {
            refusals.add("no selected evaluator identity (" + SELECTED_IDENTITY_PROPERTY
                    + ", the provider:model@hash Architecture selected after the W3 run)");
        }
        if (selectedBy == null || selectedBy.isBlank()) {
            refusals.add("no selection reference (" + SELECTED_BY_PROPERTY + ", the W3 verdict the selection rests on)");
        }
        if (!refusals.isEmpty()) {
            throw new IllegalStateException("Semantic interventions (ARP-001 Phase 2) are not qualified: "
                    + String.join("; ", refusals));
        }
        var evaluator = build.get();
        var selected = selectedIdentity.strip();
        if (!evaluator.identity().equals(selected)) {
            throw new IllegalStateException("Semantic interventions (ARP-001 Phase 2) are not qualified: this build "
                    + "constructs the evaluator " + evaluator.identity() + ", but the evaluator selected after "
                    + "qualification is " + selected + " (" + SELECTED_IDENTITY_PROPERTY + "). A verdict is "
                    + "attributable to exactly one evaluator: re-qualify " + evaluator.identity()
                    + " against the signed W3 contract and select it, or deploy the provider, model and prompt "
                    + "whose identity was qualified.");
        }
        return evaluator;
    }

    @Bean
    MaterialityGate materialityGate() {
        return new MaterialityGate();
    }

    @Bean
    @ConditionalOnBean(SemanticEvaluator.class)
    SemanticInterventionService semanticInterventionService(SemanticEvaluator evaluator, MaterialityGate gate,
                                                            InterventionService interventions, Clock clock) {
        return new SemanticInterventionService(evaluator, gate, interventions, clock);
    }
}
