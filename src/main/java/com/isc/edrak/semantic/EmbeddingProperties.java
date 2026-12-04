package com.isc.edrak.semantic;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Embedding adapter settings (CC-9, ADR-019).
 *
 * <p>Everything here is about <em>which</em> model and <em>how its profile is
 * recorded</em>. Nothing here configures a provider: credentials, endpoints and
 * model names belong to the Spring AI starter the deployment chooses, which is
 * what keeps section 2's provider independence true.
 *
 * @param provider  which adapter implements the port
 * @param version   the profile version. Increment it when the same provider and
 *                  model start behaving differently — a re-tuned hosted model
 *                  keeps its name, and without this the index would hold two
 *                  incomparable generations of vector under one profile id
 * @param model     overrides the model name in the profile. Normally empty: the
 *                  name is read from the provider, because a hard-coded one
 *                  survives a provider upgrade and makes the new vectors look
 *                  like the old ones
 * @param dimension the dimension the deployment expects, or 0 to accept
 *                  whatever the provider reports. Setting it turns a silent
 *                  provider change into a startup failure, which is the point
 * @param normalized whether the provider returns unit vectors, or null to
 *                  accept and record whatever it does. Setting it makes it an
 *                  assertion: the first vector is measured against it, and a
 *                  provider that disagrees is a startup failure rather than a
 *                  profile that misdescribes its own index
 * @param distance  how vectors are compared, which the index is built to
 *                  match. Declared rather than inferred: a collection created
 *                  for cosine cannot be queried as though it were dot product
 * @param deployment where the model runs. Two deployments of one model are not
 *                  automatically the same profile, and the A1 bake-off compares
 *                  a managed service against a self-hosted control
 * @param querySemantics how this model wants a question presented — an input
 *                  type, an instruction, or a prefix ending in a space. The
 *                  four A1 candidates disagree about this, and a model run
 *                  symmetrically when it expects asymmetry is measured below its
 *                  real quality while producing valid-looking vectors
 * @param documentSemantics the same for stored text. Unlike the query side this
 *                  changes what is in the index, so altering it invalidates the
 *                  projection and forces a rebuild
 * @param deploymentIdentity which endpoint or artifact produced the vectors — a
 *                  region, a host, a self-hosted checkpoint revision. Required
 *                  for A1 reproducibility and <strong>never a credential</strong>
 */
@ConfigurationProperties(prefix = "edrak.semantic.embedding")
public record EmbeddingProperties(
        EmbeddingProvider provider,
        String version,
        String model,
        int dimension,
        Boolean normalized,
        EmbeddingProfile.DistanceStrategy distance,
        EmbeddingProfile.DeploymentMode deployment,
        String querySemantics,
        String documentSemantics,
        String deploymentIdentity) {

    public EmbeddingProperties {
        provider = provider == null ? EmbeddingProvider.HASHING : provider;
        version = version == null || version.isBlank() ? "v1" : version;
        model = model == null || model.isBlank() ? null : model.strip();
        dimension = Math.max(dimension, 0);
        distance = distance == null ? EmbeddingProfile.DistanceStrategy.COSINE : distance;
        // A Spring AI provider is a service by default; only the in-JVM
        // placeholder is embedded, and it does not read these properties.
        deployment = deployment == null
                ? EmbeddingProfile.DeploymentMode.MANAGED_SERVICE : deployment;
        // Not stripped: a model whose prefix is "query: " needs the trailing
        // space, and silently trimming it would change every vector produced
        // while leaving the configuration looking correct.
        querySemantics = emptyToNull(querySemantics);
        documentSemantics = emptyToNull(documentSemantics);
        deploymentIdentity = deploymentIdentity == null || deploymentIdentity.isBlank()
                ? null : deploymentIdentity.strip();
    }

    private static String emptyToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    /** Whether the deployment pinned a dimension for the provider to match. */
    public boolean hasExpectedDimension() {
        return dimension > 0;
    }
}
