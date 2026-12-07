package com.isc.edrak.semantic;

import com.isc.edrak.common.Classification;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The most sensitive classification that may be sent to the embedding provider
 * to be projected (ADR-052, condition 1).
 *
 * <p>Projection embeds an object's text, and embedding sends that text to
 * whoever runs the model. Under a managed provider that is outside the
 * boundary: through OpenRouter to OpenAI, on a key with no DPA and no
 * no-training control on record (ruling R5's unmet condition). Until this
 * existed, {@link SemanticProjector} embedded every confirmed version whatever
 * its classification, and the environment contract's promise that CONFIDENTIAL
 * and RESTRICTED "are excluded from projection" was kept only by nobody
 * confirming anything above INTERNAL.
 *
 * <p>The ceiling applies by where the model runs, read from the active
 * profile's {@link EmbeddingProfile.DeploymentMode}:
 * <ul>
 *   <li>{@code MANAGED_SERVICE}: {@code managed} (default INTERNAL). An object
 *       above it is not embedded; any point it already had is removed, so a
 *       later version raised above the ceiling takes its earlier vector with
 *       it.</li>
 *   <li>{@code SELF_HOSTED} and {@code EMBEDDED}: no ceiling. Text stays in the
 *       boundary, which is why R5 names the sovereign path the target for
 *       restricted data.</li>
 * </ul>
 *
 * <p>An object above the ceiling is still canonical, still readable by anyone
 * cleared for it, and still found by lexical recall; it is withheld from the
 * semantic index only, and the consistency check counts it as withheld rather
 * than missing. Raising {@code managed} is Compliance's decision, once R5 is
 * closed — not a tuning knob.
 *
 * <p>A <em>question</em> is embedded to search the index and has no
 * classification of its own; since mining checklist C-10 it is held to this
 * ceiling by its confidentiality marker ({@link QueryCeiling}), so a question
 * a person marks confidential does not reach the managed provider.
 *
 * @param managed the ceiling under a managed provider; null means INTERNAL
 */
@ConfigurationProperties(prefix = "edrak.semantic.projection-ceiling")
public record ProjectionCeiling(Classification managed) {

    public ProjectionCeiling {
        managed = managed == null ? Classification.INTERNAL : managed;
    }

    /** The ceiling under this profile; RESTRICTED (no ceiling) unless the provider is managed. */
    public Classification under(EmbeddingProfile profile) {
        return profile != null && profile.deployment() == EmbeddingProfile.DeploymentMode.MANAGED_SERVICE
                ? managed
                : Classification.RESTRICTED;
    }

    /** Whether an object of this classification may be sent to this profile's provider. */
    public boolean admits(EmbeddingProfile profile, Classification classification) {
        if (classification == null) {
            // Unclassified is not "public": refuse rather than guess, under a ceiling.
            return under(profile) == Classification.RESTRICTED;
        }
        return under(profile).isAtLeastAsSensitiveAs(classification);
    }
}
