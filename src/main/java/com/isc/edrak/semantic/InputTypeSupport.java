package com.isc.edrak.semantic;

import org.springframework.ai.embedding.EmbeddingRequest;

import java.util.List;

/**
 * How one provider is asked for a vector with an input type.
 *
 * <p>Two conventions exist among the A1 candidates for telling an asymmetric
 * model whether it is looking at a question or a passage. A prefix is part of
 * the text and {@link SpringAiEmbeddingModel} applies it by itself. An
 * {@code input_type} is an API parameter — Cohere's and Voyage's convention —
 * carried in that provider's own {@code EmbeddingOptions} implementation, which
 * Spring AI's generic options do not model and Edrak cannot compile against
 * until that provider's starter is on the classpath.
 *
 * <p>So this is the seam: one implementation per provider that uses the
 * convention, contributed as a bean alongside that provider's starter, and
 * nothing else in Edrak names the provider. The adapter honours a declared
 * {@code input-type:<value>} only when an implementation says it applies to the
 * configured delegate; otherwise it refuses to start, exactly as before, because
 * the alternative is scoring a candidate symmetrically it declared asymmetric
 * and reporting the number as that model's quality (activation directive §3).
 *
 * <p>Authorized by the Architect Team's final directive of 2026-09-11 as the
 * one engineering item open while A1 is: "provider-specific adapter work
 * required to execute the four A1 candidates".
 */
public interface InputTypeSupport {

    /**
     * Whether this implementation knows how to build requests for the given
     * delegate. A support bean for one provider must not be applied to another
     * provider's model just because both happen to be on the classpath.
     */
    boolean supports(org.springframework.ai.embedding.EmbeddingModel delegate);

    /**
     * A request for these texts, carrying the input type the way this provider
     * expects it — typically inside its own {@code EmbeddingOptions}.
     *
     * @param texts     what to embed, in order
     * @param inputType the declared value, verbatim: {@code search_query},
     *                  {@code search_document}, or whatever the provider names
     *                  its types. The adapter passes it through and does not
     *                  interpret it.
     */
    EmbeddingRequest request(List<String> texts, String inputType);
}
