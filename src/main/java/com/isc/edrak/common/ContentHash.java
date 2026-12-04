package com.isc.edrak.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * SHA-256 content hashing for canonical integrity checks (section 17).
 *
 * <p>The hash of a knowledge version covers exactly the semantic content that
 * must not change once the version is CONFIRMED.
 */
public final class ContentHash {

    private ContentHash() {
    }

    public static String sha256Hex(String value) {
        return sha256Hex(value.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Hashes raw bytes. Used for uploaded originals, where the hash is the
     * duplicate and integrity key for the artifact (section 7) and must be
     * taken over the exact bytes stored, not over a decoded interpretation.
     */
    public static String sha256Hex(byte[] value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required but unavailable.", exception);
        }
    }
}
