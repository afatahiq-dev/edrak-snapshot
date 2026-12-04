package com.isc.edrak.semantic;

/**
 * Text to vector (specification section 9).
 *
 * <p>A port, for the same reason extraction is one: section 2 requires model
 * and provider independence, and section 26 puts embedding adapters with AI
 * Engineering. Edrak's projection architecture must not depend on which model
 * is chosen, and choosing one here would preempt a decision that is subject to
 * enterprise approval (section 3).
 *
 * <p>Implementations must be deterministic for a given profile: the same text
 * must produce the same vector, or a rebuild would produce an index that
 * disagrees with the one it replaced.
 */
public interface EmbeddingModel {

    /** The profile these vectors are produced under. */
    EmbeddingProfile profile();

    /**
     * Embeds text that is being stored and will be searched against.
     *
     * @param text normalized semantic text, never secrets or raw binary
     *             (section 9.3)
     */
    float[] embedDocument(String text);

    /**
     * Embeds text that is being searched with.
     *
     * <p>Separate from {@link #embedDocument} because most current multilingual
     * models are asymmetric: they expect a different prefix, instruction or
     * input type for a passage than for the question asked of it, and put the
     * two into the same space only when told which is which. A single symmetric
     * call measures such a model below its real retrieval quality — and it does
     * so silently, because the vectors are still valid and the results are
     * still ranked.
     *
     * <p>The hashing placeholder is symmetric and implements both identically,
     * so nothing changes until a real model arrives. The point of splitting it
     * now is that the boundary is ready before the candidates are compared
     * through it, rather than after.
     */
    float[] embedQuery(String text);

    /**
     * Several stored texts at once, in order. One call per text unless an
     * adapter can batch; the noise-floor calibration (ADR-063) embeds a hundred
     * texts once per profile and should not pay a hundred round trips for it.
     */
    default java.util.List<float[]> embedDocuments(java.util.List<String> texts) {
        var out = new java.util.ArrayList<float[]>(texts.size());
        for (var text : texts) {
            out.add(embedDocument(text));
        }
        return out;
    }
}
