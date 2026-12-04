package com.isc.edrak.semantic;

import com.isc.edrak.common.ArabicFold;

import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

/**
 * The default embedding adapter: deterministic, offline, and lexical.
 *
 * <p><strong>This is not a semantic model.</strong> It projects token and
 * character-bigram hashes into a fixed-dimension vector and normalises it —
 * closer to hashed TF than to a sentence transformer. Two passages that mean
 * the same thing in different words will not match; two that share vocabulary
 * will.
 *
 * <p>It is the default because the alternative is worse. Section 26 assigns
 * embedding adapters to AI Engineering and section 3 makes provider pinning
 * subject to approval, so shipping a specific model here would preempt someone
 * else's decision. Meanwhile M3's actual deliverables — the collection schema,
 * the payload filters, the outbox projector, the rebuild command — need an
 * embedding to exist, not a good one, and they are fully testable with a model
 * that costs nothing, needs no API key and returns the same vector every time.
 *
 * <p>Replacing it is one bean. The profile changes with it, which the projector
 * detects and turns into a required rebuild rather than an index quietly
 * holding vectors from two different models.
 */
public class HashingEmbeddingModel implements EmbeddingModel {

    static final String MODEL = "hashing";
    // v2 (ADR-062): text is folded by ArabicFold before it is tokenised, so a
    // v1 vector of marked Arabic is not comparable; the new profile makes the
    // projector require a rebuild instead of mixing the two.
    static final String VERSION = "v2";
    static final int DIMENSION = 384;

    private static final int MINIMUM_TOKEN_LENGTH = 2;

    private final EmbeddingProfile profile = new EmbeddingProfile(
            EmbeddingProvider.HASHING, MODEL, VERSION, DIMENSION, true,
            EmbeddingProfile.DistanceStrategy.COSINE,
            EmbeddingProfile.DeploymentMode.EMBEDDED);

    @Override
    public EmbeddingProfile profile() {
        return profile;
    }

    /**
     * Symmetric by construction: a hash of tokens has no notion of a question
     * as against a passage. Both entry points resolve to the same vector, which
     * is the honest behaviour for this placeholder and the reason splitting the
     * interface changes nothing until a real model arrives.
     */
    @Override
    public float[] embedDocument(String text) {
        return embed(text);
    }

    @Override
    public float[] embedQuery(String text) {
        return embed(text);
    }

    /** Package-private: the arithmetic itself, which its own test exercises directly. */
    float[] embed(String text) {
        var vector = new float[DIMENSION];
        if (text == null || text.isBlank()) {
            // A zero vector matches nothing, which is the honest answer for
            // text that says nothing.
            return vector;
        }
        var tokens = ArabicFold.fold(text).split("[^\\p{L}\\p{N}]+");
        String previous = null;
        for (var token : tokens) {
            if (token.length() < MINIMUM_TOKEN_LENGTH) {
                continue;
            }
            add(vector, token, 1.0f);
            if (previous != null) {
                // Adjacent pairs carry a little word order, so "identity before
                // assessment" is not identical to "assessment before identity".
                add(vector, previous + " " + token, 0.5f);
            }
            previous = token;
        }
        return normalize(vector);
    }

    private void add(float[] vector, String term, float weight) {
        var checksum = new CRC32();
        checksum.update(term.getBytes(StandardCharsets.UTF_8));
        var hash = checksum.getValue();
        var bucket = (int) Math.floorMod(hash, DIMENSION);
        // A sign derived from the hash keeps unrelated terms from piling up in
        // the same direction as collisions accumulate.
        var sign = ((hash >> 32) & 1L) == 0L ? 1.0f : -1.0f;
        vector[bucket] += weight * sign;
    }

    private float[] normalize(float[] vector) {
        var sumOfSquares = 0.0d;
        for (var value : vector) {
            sumOfSquares += (double) value * value;
        }
        if (sumOfSquares == 0.0d) {
            return vector;
        }
        var length = (float) Math.sqrt(sumOfSquares);
        for (var index = 0; index < vector.length; index++) {
            vector[index] /= length;
        }
        return vector;
    }
}
