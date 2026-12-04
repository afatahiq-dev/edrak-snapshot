package com.isc.edrak.semantic;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.model.ModelDescription;

import java.util.List;

/**
 * The real embedding adapter (CC-9, ADR-019): Edrak's port over whichever
 * Spring AI {@code EmbeddingModel} the deployment has configured.
 *
 * <p>It names no provider. Section 2 requires model and provider independence
 * and section 3 makes pinning one subject to enterprise approval, so the
 * multilingual model is a starter on the classpath and a property in the
 * environment — never a dependency in this file. Any Spring AI embedding
 * starter satisfies it, which is what makes "use a real multilingual model" a
 * deployment decision rather than a code change.
 *
 * <h2>The profile is read from the provider, not declared</h2>
 * <p>Model name and dimension come from the provider itself, on a single probe
 * call made the first time a profile is needed. A hard-coded profile survives a
 * provider upgrade, and vectors from the new model would then be stored under
 * the old profile id — precisely the silent degradation section 9.3's profile
 * exists to prevent. Reading them means an upgrade changes the profile id,
 * which the projector already treats as a required rebuild.
 *
 * <p>The probe is lazy rather than done at construction so that a provider
 * being down delays projection instead of preventing the service from starting.
 * Canonical memory does not depend on the index (ADR-001) and must stay
 * available when it is unreachable.
 *
 * <h2>Failure is loud</h2>
 * <p>There is no fallback. See {@link EmbeddingException}.
 *
 * <h2>Determinism, honestly</h2>
 * <p>{@link EmbeddingModel} asks implementations to be deterministic for a
 * given profile. A hosted provider can only promise that approximately: the
 * same text may return vectors that differ in the last bits, and a provider may
 * re-tune a model without renaming it. Two consequences, both handled rather
 * than assumed away. Small numeric drift is harmless, because nothing compares
 * vectors for equality — the index compares them by distance, and the content
 * hash that decides whether re-projection is needed is over canonical text, not
 * over the vector. Silent re-tuning is not harmless, which is why
 * {@code edrak.semantic.embedding.version} exists: it is the operator's way to
 * declare that the same model now behaves differently, and it changes the
 * profile id, and therefore forces the rebuild that a re-tune actually needs.
 */
public class SpringAiEmbeddingModel implements EmbeddingModel {

    private static final Logger log = LoggerFactory.getLogger(SpringAiEmbeddingModel.class);

    /**
     * Probe text for profile discovery. Deliberately trivial and language
     * neutral: it is measured, never stored, and it must not be anything a
     * provider could log as enterprise content (section 9.3).
     */
    static final String PROBE_TEXT = "edrak";

    /**
     * A unit vector's length after floating-point accumulation is not exactly
     * 1. This is wide enough for a 3072-dimension float sum and far tighter
     * than the difference between a normalised provider and one that is not.
     */
    private static final double NORMALIZATION_TOLERANCE = 1e-3;

    private final org.springframework.ai.embedding.EmbeddingModel delegate;
    private final EmbeddingProperties properties;
    private final InputTypeSupport inputTypes;

    private volatile EmbeddingProfile profile;

    public SpringAiEmbeddingModel(org.springframework.ai.embedding.EmbeddingModel delegate,
                                  EmbeddingProperties properties) {
        this(delegate, properties, null);
    }

    /**
     * @param inputTypes how to carry an {@code input_type} to this provider, or
     *                   null when no provider on the classpath contributed one.
     *                   Absent, a declared input type is refused at startup
     */
    public SpringAiEmbeddingModel(org.springframework.ai.embedding.EmbeddingModel delegate,
                                  EmbeddingProperties properties,
                                  InputTypeSupport inputTypes) {
        this.delegate = delegate;
        this.properties = properties;
        this.inputTypes = inputTypes;
    }

    @Override
    public EmbeddingProfile profile() {
        var resolved = profile;
        if (resolved == null) {
            synchronized (this) {
                resolved = profile;
                if (resolved == null) {
                    resolved = discoverProfile();
                    profile = resolved;
                }
            }
        }
        return resolved;
    }

    /**
     * Marks a semantics declaration this adapter can honour: the text after it
     * is prepended to the input.
     *
     * <p>Deliberately explicit rather than inferred. {@code "query: "} as a bare
     * value could be a prefix or the name of a convention, and an adapter that
     * guesses would silently embed the word "query" into every vector.
     */
    private static final String PREFIX_CONVENTION = "prefix:";

    /**
     * Marks a semantics declaration carried as an API parameter rather than as
     * text: the value after it is handed, verbatim, to the provider's
     * {@link InputTypeSupport}. Honoured only when one applies to the
     * configured delegate.
     */
    private static final String INPUT_TYPE_CONVENTION = "input-type:";

    /**
     * A passage and a question, presented the way the configured model asks for
     * them.
     *
     * <p>§3 of the activation directive is explicit that a candidate must be
     * evaluated using its own query and document semantics, and that the four
     * must not be forced through one symmetric call. Most current multilingual
     * models are asymmetric: they place a passage and the question asked of it
     * in the same space only when told which is which, and a model run
     * symmetrically is measured below its real quality while producing vectors
     * that look entirely valid.
     *
     * <p>What is applied is <em>declared</em>, never guessed —
     * {@code edrak.semantic.embedding.query-semantics} and its document
     * counterpart. A prefix this adapter invented would bake one vendor's
     * convention into a port whose whole purpose is provider independence.
     */
    @Override
    public float[] embedDocument(String text) {
        return embed(profile().documentSemantics(), text);
    }

    @Override
    public float[] embedQuery(String text) {
        return embed(profile().querySemantics(), text);
    }

    /**
     * One batched provider call when stored text is embedded as it is (no
     * prefix, no input type) and none of it is blank; otherwise one call per
     * text, exactly as {@link #embedDocument} would make them.
     */
    @Override
    public List<float[]> embedDocuments(List<String> texts) {
        if (profile().documentSemantics() != null || texts.stream().anyMatch(t -> t == null || t.isBlank())) {
            return EmbeddingModel.super.embedDocuments(texts);
        }
        List<float[]> vectors;
        try {
            vectors = delegate.embed(texts);
        } catch (RuntimeException failure) {
            throw new EmbeddingException("Embedding provider %s failed to embed %d texts under profile %s."
                    .formatted(delegate.getClass().getName(), texts.size(), profile().semanticProfileId()), failure);
        }
        if (vectors == null || vectors.size() != texts.size()) {
            throw new EmbeddingException("Embedding provider returned %d vectors for %d texts."
                    .formatted(vectors == null ? 0 : vectors.size(), texts.size()));
        }
        for (var vector : vectors) {
            if (vector == null || vector.length != profile().dimension()) {
                throw new EmbeddingException("Embedding provider returned %d dimensions but profile %s expects %d."
                        .formatted(vector == null ? 0 : vector.length, profile().semanticProfileId(),
                                profile().dimension()));
            }
        }
        return vectors;
    }

    /**
     * Embeds text the way the declared convention asks for it.
     *
     * <p>Blank text is answered without a provider call whatever the
     * convention: prefixing nothing produces a vector for the prefix alone —
     * a confident embedding of the word "query" — and an input type on nothing
     * is no better. Both are worse than the zero vector {@link #embed(String)}
     * returns.
     */
    float[] embed(String semantics, String text) {
        if (semantics == null || text == null || text.isBlank()) {
            return embed(text);
        }
        if (semantics.startsWith(PREFIX_CONVENTION)) {
            return embed(semantics.substring(PREFIX_CONVENTION.length()) + text);
        }
        // Discovery already refused anything else, so this is the input-type
        // convention with a support that applies.
        var inputType = semantics.substring(INPUT_TYPE_CONVENTION.length());
        return vectorOf(() -> delegate.call(inputTypes.request(List.of(text), inputType))
                .getResults().getFirst().getOutput());
    }

    /**
     * Refuses at startup rather than scoring a candidate symmetrically it
     * declared asymmetric.
     *
     * <p>Two conventions exist among the A1 candidates and only one is reachable
     * here. A prefix or instruction is part of the text and this adapter applies
     * it. An {@code input_type} parameter — Cohere's and Voyage's convention —
     * is an API argument carried in a provider-specific
     * {@code EmbeddingOptions} implementation, and Spring AI's
     * {@code embed(String)} does not carry one. Reaching it needs
     * {@code call(EmbeddingRequest)} with that provider's options class, which
     * is per-candidate adapter work at acquisition time.
     *
     * <p>The failure is loud and at startup because the alternative is the exact
     * outcome §3 forbids: a candidate declares {@code input_type=search_query},
     * the adapter cannot apply it, embeds symmetrically, and reports a number
     * that reads as the model's cross-language quality and is not.
     */
    private void requireSupportedSemantics(String field, String semantics) {
        if (semantics == null || semantics.startsWith(PREFIX_CONVENTION)) {
            return;
        }
        if (semantics.startsWith(INPUT_TYPE_CONVENTION)) {
            if (inputTypes != null && inputTypes.supports(delegate)) {
                return;
            }
            throw new IllegalStateException(("""
                    edrak.semantic.embedding.%s declares "%s", and no InputTypeSupport on the \
                    classpath applies to %s. An input-type parameter needs call(EmbeddingRequest) \
                    with the provider's own EmbeddingOptions, which is adapter work for that \
                    candidate and must be done before it is scored — not after: contribute an \
                    InputTypeSupport bean beside the provider's starter. Refusing to start \
                    rather than embedding symmetrically and reporting the result as this \
                    model's quality."""
                    ).formatted(field, semantics, delegate.getClass().getName()));
        }
        throw new IllegalStateException(("""
                edrak.semantic.embedding.%s declares "%s", which this adapter cannot apply. \
                It understands "prefix:<text>", where the text is prepended to the input, and \
                "input-type:<value>", where the value is carried as the provider's own API \
                parameter through an InputTypeSupport for that provider. An input-type \
                parameter needs call(EmbeddingRequest) with the provider's own EmbeddingOptions, \
                which is adapter work for that candidate and must be done before it is scored \
                — not after. Refusing to start rather than embedding symmetrically and \
                reporting the result as this model's quality."""
                ).formatted(field, semantics));
    }

    /** Package-private: the symmetric path, which its own test drives. */
    float[] embed(String text) {
        if (text == null || text.isBlank()) {
            // Matches the placeholder's answer for text that says nothing, and
            // spends no provider call on it.
            return new float[profile().dimension()];
        }
        return vectorOf(() -> delegate.embed(text));
    }

    /**
     * One provider call, with the failure and dimension handling every path
     * shares — a vector that arrived through {@code call(EmbeddingRequest)} is
     * held to the same profile as one that arrived through {@code embed}.
     */
    private float[] vectorOf(java.util.function.Supplier<float[]> call) {
        var active = profile();
        float[] vector;
        try {
            vector = call.get();
        } catch (RuntimeException failure) {
            throw new EmbeddingException(
                    "Embedding provider %s failed to embed text under profile %s."
                            .formatted(delegate.getClass().getName(), active.semanticProfileId()), failure);
        }
        if (vector == null || vector.length != active.dimension()) {
            // The provider changed dimension underneath a running service. The
            // index is configured for the old one, so every write from here
            // would be rejected or wrong; say which profile expected what.
            throw new EmbeddingException(
                    "Embedding provider returned %d dimensions but profile %s expects %d. "
                            .formatted(vector == null ? 0 : vector.length, active.semanticProfileId(),
                                    active.dimension())
                            + "The provider or its model has changed; a rebuild under a new "
                            + "profile is required.");
        }
        return vector;
    }

    /**
     * One probe call, which yields everything the profile needs: the model the
     * provider says it used, the dimension it actually returns, and whether the
     * vectors are unit length.
     */
    private EmbeddingProfile discoverProfile() {
        org.springframework.ai.embedding.EmbeddingResponse response;
        try {
            response = delegate.embedForResponse(List.of(PROBE_TEXT));
        } catch (RuntimeException failure) {
            throw new EmbeddingException(
                    "Could not reach the embedding provider %s to establish its profile. "
                            .formatted(delegate.getClass().getName())
                            + "Projection and semantic search stay unavailable until it "
                            + "answers; canonical memory is unaffected.", failure);
        }
        if (response == null || response.getResults() == null || response.getResults().isEmpty()) {
            throw new EmbeddingException(
                    "Embedding provider %s returned no vector for the profile probe."
                            .formatted(delegate.getClass().getName()));
        }
        var probe = response.getResults().getFirst().getOutput();
        if (probe == null || probe.length == 0) {
            throw new EmbeddingException(
                    "Embedding provider %s returned an empty vector for the profile probe."
                            .formatted(delegate.getClass().getName()));
        }

        var model = resolveModelName(response);
        var dimension = probe.length;
        if (properties.hasExpectedDimension() && properties.dimension() != dimension) {
            throw new EmbeddingException(
                    ("Embedding provider %s returns %d dimensions but "
                            + "edrak.semantic.embedding.dimension declares %d. Either the "
                            + "configured model changed or the property is stale; both need a "
                            + "decision, because the collection is created for one of them.")
                            .formatted(model, dimension, properties.dimension()));
        }
        var normalized = resolveNormalization(probe, model);

        requireSupportedSemantics("query-semantics", properties.querySemantics());
        requireSupportedSemantics("document-semantics", properties.documentSemantics());

        var discovered = new EmbeddingProfile(
                EmbeddingProvider.SPRING_AI, model, properties.version(), dimension, normalized,
                properties.distance(), properties.deployment(),
                properties.querySemantics(), properties.documentSemantics(),
                properties.deploymentIdentity());
        log.info("Embedding provider {} resolved to profile {} ({} dimensions, {}).",
                delegate.getClass().getSimpleName(), discovered.semanticProfileId(), dimension,
                normalized ? "unit vectors" : "unnormalised vectors");
        return discovered;
    }

    /**
     * Preference order: what the operator pinned, then what the provider said
     * it used for this very call, then what the bean says it is, then the class
     * itself. Only the first is a decision; the rest are the provider
     * describing itself with decreasing precision.
     */
    private String resolveModelName(org.springframework.ai.embedding.EmbeddingResponse response) {
        if (properties.model() != null) {
            log.info("Embedding model name pinned to {} by configuration; the provider's own "
                    + "name is not being used.", properties.model());
            return properties.model();
        }
        var metadata = response.getMetadata();
        if (metadata != null && metadata.getModel() != null && !metadata.getModel().isBlank()) {
            return metadata.getModel();
        }
        if (delegate instanceof ModelDescription description
                && description.getName() != null && !description.getName().isBlank()) {
            return description.getName();
        }
        // Still derived from the provider, but coarse: two models behind one
        // bean class would share a profile id, so say so rather than let the
        // profile quietly under-describe the index.
        var fallback = delegate.getClass().getSimpleName();
        log.warn("Embedding provider {} reports no model name. Falling back to the bean class "
                + "for the profile id. Set edrak.semantic.embedding.model so a change of "
                + "model behind this bean is visible as a change of profile.", fallback);
        return fallback;
    }

    /**
     * The profile records whether vectors are unit length. Undeclared, it is
     * measured — a guess would be a profile that misdescribes its own index,
     * and the probe is already back so measuring costs nothing. Declared, it
     * becomes an assertion, which is how a deployment notices a provider that
     * changed its output rather than its name.
     */
    private boolean resolveNormalization(float[] probe, String model) {
        var sumOfSquares = 0.0d;
        for (var value : probe) {
            sumOfSquares += (double) value * value;
        }
        var length = Math.sqrt(sumOfSquares);
        var observed = Math.abs(length - 1.0d) <= NORMALIZATION_TOLERANCE;
        var declared = properties.normalized();
        if (declared != null && declared != observed) {
            throw new EmbeddingException(
                    ("Embedding provider %s returns vectors of length %.6f, so "
                            + "edrak.semantic.embedding.normalized=%s is wrong; it should be %s. "
                            + "The profile is what a future migration is judged against, and it "
                            + "must not describe the index inaccurately.")
                            .formatted(model, length, declared, observed));
        }
        return observed;
    }
}
