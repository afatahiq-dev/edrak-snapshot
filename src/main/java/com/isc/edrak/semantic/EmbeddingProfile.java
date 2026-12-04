package com.isc.edrak.semantic;

/**
 * The embedding settings a stored vector was produced under (section 9.3:
 * "Embedding model + dimension + normalization settings are versioned as an
 * embedding profile").
 *
 * <p>Vectors from different profiles are not comparable, even though nothing
 * about the canonical records changed. Recording the profile on every projected
 * point and in {@code projection_state} is what makes a model change a detected
 * migration rather than a silent degradation of every search result.
 *
 * @param model      identifies the embedding implementation
 * @param version    increments when the same implementation changes behaviour
 * @param dimension  vector length; must match the collection's configuration
 * @param normalized whether vectors are unit length, which decides whether
 *                   cosine and dot product agree
 * @param querySemantics how query text is presented to the model — an input
 *                   type, instruction or prefix. Recorded because A1 compares
 *                   four models that disagree about this, and a candidate run
 *                   through the wrong one is measured below its real quality
 *                   while producing perfectly valid-looking vectors
 * @param documentSemantics the same for stored text
 * @param deploymentIdentity which endpoint or artifact produced these vectors —
 *                   a region, a host, a self-hosted checkpoint revision.
 *                   <strong>Never a credential.</strong> It exists because the
 *                   A1 package must be reproducible, and "voyage-4-large" does
 *                   not say which deployment answered
 */
public record EmbeddingProfile(EmbeddingProvider provider, String model, String version,
                               int dimension, boolean normalized,
                               DistanceStrategy distance, DeploymentMode deployment,
                               String querySemantics, String documentSemantics,
                               String deploymentIdentity) {

    /** {@code projection_state.embedding_profile} is VARCHAR(96). */
    private static final int MAX_ID_LENGTH = 96;

    public EmbeddingProfile {
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("An embedding profile needs a model name.");
        }
        if (dimension <= 0) {
            throw new IllegalArgumentException("Embedding dimension must be positive.");
        }
        provider = provider == null ? EmbeddingProvider.HASHING : provider;
        distance = distance == null ? DistanceStrategy.COSINE : distance;
        deployment = deployment == null ? DeploymentMode.EMBEDDED : deployment;
        // Not stripped, unlike the identity below. A model whose convention is
        // "prefix:query: " needs that trailing space, and trimming it changes
        // every vector the model produces while leaving the configuration
        // looking exactly right. EmbeddingProperties guards this on the way in;
        // guarding it there and discarding it here is how the space was lost.
        querySemantics = emptyToNull(querySemantics);
        documentSemantics = emptyToNull(documentSemantics);
        deploymentIdentity = blankToNull(deploymentIdentity);
    }

    /**
     * The profile as it was before input semantics were recorded.
     *
     * <p>Kept so the hashing placeholder and every existing call site stay
     * unchanged. A model that declares nothing about how it wants its input
     * presented is symmetric, which is exactly what every profile implicitly
     * was.
     */
    public EmbeddingProfile(EmbeddingProvider provider, String model, String version,
                            int dimension, boolean normalized,
                            DistanceStrategy distance, DeploymentMode deployment) {
        this(provider, model, version, dimension, normalized, distance, deployment,
                null, null, null);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** Keeps significant whitespace; only genuinely empty becomes null. */
    private static String emptyToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    /**
     * Whether the model wants queries and documents presented differently.
     *
     * <p>Derived rather than declared, so the two cannot disagree.
     */
    public boolean asymmetric() {
        return !java.util.Objects.equals(querySemantics, documentSemantics);
    }

    /**
     * How vectors are compared. Recorded rather than assumed because it is a
     * property of the model that the index has to be built to match: a
     * collection created for cosine cannot be queried as though it were dot
     * product, and a candidate evaluated under the wrong metric is evaluated
     * below its real quality.
     */
    public enum DistanceStrategy {
        COSINE, DOT_PRODUCT, EUCLIDEAN
    }

    /**
     * Where the model runs. Two deployments of the same model are not
     * automatically the same profile — a self-hosted checkpoint can drift from
     * a managed endpoint, and quantization can change vectors without changing
     * the model's name. The bake-off compares a managed service against a
     * self-hosted control, so this has to be visible.
     */
    public enum DeploymentMode {
        /** In this JVM. The hashing placeholder, and nothing else. */
        EMBEDDED,
        /** A managed API the enterprise does not operate. */
        MANAGED_SERVICE,
        /** A model the enterprise runs itself. */
        SELF_HOSTED
    }

    /**
     * <strong>Semantic Profile Identity</strong> — everything about how this
     * model is configured, including how it is asked a question.
     *
     * <p>This is what the model <em>is</em>. It names the provider, the model,
     * its version, its dimension, how vectors are compared, where it runs, and
     * both sides of its input convention. Two runs sharing this identity were
     * produced by the same model configured the same way, and an evidence
     * package reporting anything less than this cannot be reproduced from.
     *
     * <p>Distinct from {@link #projectionCompatibilityId()}, and the distinction
     * is the point: a change here does not necessarily invalidate an index.
     */
    public String semanticProfileId() {
        var base = projectionCompatibilityId();
        return querySemantics == null ? base : base + ":q" + digestOf(querySemantics);
    }

    /**
     * <strong>Projection Compatibility Identity</strong> — what decides whether
     * a stored vector is still valid.
     *
     * <p>Recorded on every projected point and in {@code projection_state}, and
     * compared on every consistency check. Two profiles sharing this identity
     * produce vectors that belong in the same index; two that differ do not, and
     * mixing them is a silent degradation of every search result that no
     * consistency check could detect.
     *
     * <p><strong>Query semantics are deliberately absent.</strong> Changing how a
     * question is presented changes the query vector and nothing in Qdrant.
     * Including it here would order a full re-projection of the entire corpus to
     * fix a prefix — expensive, and wrong in a way that looks diligent. Document
     * semantics and deployment identity <em>are</em> here, because both change
     * what is stored.
     */
    public String projectionCompatibilityId() {
        var base = "%s:%s:%s:%d:%s:%s".formatted(
                provider, model, version, dimension, distance, deployment);
        var stored = storedVectorDiscriminator();
        var id = stored == null ? base : base + ":" + stored;
        if (id.length() > MAX_ID_LENGTH) {
            throw new IllegalStateException(
                    ("Projection compatibility id is %d characters and projection_state stores "
                            + "%d: %s. Shorten the deployment identity — it names a deployment, "
                            + "it is not a description of one.")
                            .formatted(id.length(), MAX_ID_LENGTH, id));
        }
        return id;
    }

    /**
     * A short digest of everything that changes the vectors <em>in the index</em>.
     *
     * <p>The asymmetry here is the point, and it is easy to get wrong in the
     * expensive direction. Document semantics and deployment identity change
     * what is stored, so a change to either must invalidate the projection and
     * force a rebuild. <strong>Query semantics do not.</strong> Changing how a
     * question is presented changes the query vector and nothing in Qdrant, so
     * folding it into this id would order a full re-projection of the entire
     * corpus to fix a prefix — expensive, and wrong in a way that looks
     * diligent.
     *
     * <p>Returns null when neither is declared, so a profile that says nothing
     * about its input keeps the id it had before this field existed. Adding a
     * field must not invalidate an index that was already correct.
     */
    private String storedVectorDiscriminator() {
        if (documentSemantics == null && deploymentIdentity == null) {
            return null;
        }
        return digestOf((documentSemantics == null ? "" : documentSemantics)
                + '\u001E' + (deploymentIdentity == null ? "" : deploymentIdentity));
    }

    private static String digestOf(String basis) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(basis.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest).substring(0, 8);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the platform.", impossible);
        }
    }

    /**
     * The operational facts §2 of the activation directive requires per
     * candidate, as an ordered map for the evidence package.
     */
    public java.util.Map<String, String> asEvidence() {
        var facts = new java.util.LinkedHashMap<String, String>();
        facts.put("provider", provider.name());
        facts.put("model", model);
        facts.put("modelVersion", version);
        facts.put("dimensions", String.valueOf(dimension));
        facts.put("normalization", normalized ? "unit" : "unnormalised");
        facts.put("distanceStrategy", distance.name());
        facts.put("deploymentMode", deployment.name());
        facts.put("querySemantics", querySemantics == null ? "symmetric" : querySemantics);
        facts.put("documentSemantics", documentSemantics == null ? "symmetric" : documentSemantics);
        facts.put("deploymentIdentity",
                deploymentIdentity == null ? "not declared" : deploymentIdentity);
        facts.put("semanticProfileId", semanticProfileId());
        facts.put("projectionCompatibilityId", projectionCompatibilityId());
        return facts;
    }
}
