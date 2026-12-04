package com.isc.edrak.mcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * When a repeated requestId is a retry, and when it is a different call
 * (specification §16.2; ARP-001 §15; ADR-065).
 *
 * <p>The idempotency key was {@code (caller, tool, requestId)} and nothing
 * else. On 10 October 2026 Labeeb proposed «لازم نتاكد بيت بيت» — a takaful
 * customer's central requirement — with a requestId another of its
 * conversations had used an hour earlier. EdrakQi answered
 * {@code replayed: true} with that other conversation's KN-00000262, nothing
 * was recorded, and Labeeb told the customer it was. A retry is the same call
 * again; a different title, content and conversation under a reused id is
 * not a retry, and "safe on retry" is not a licence to swallow it.
 *
 * <p>So a replay needs the same conversation and the same content hash.
 * Anything else is refused with a sentence that says what to do. A row written
 * before V083 carries no hash, cannot be shown to be the same call, and is
 * refused the same way — the safe failure is asking for a new id, never
 * returning somebody else's object as success.
 */
final class ToolReplay {

    private ToolReplay() {
    }

    /** A requestId reused for a different call. */
    public static class RequestIdReusedException extends IllegalArgumentException {
        public RequestIdReusedException(String message) {
            super(message);
        }
    }

    /**
     * A stable hash of what a call carried. Null and empty lists hash alike,
     * and so do null and blank strings, because a retry may spell "nothing"
     * either way.
     */
    static String hash(String tool, Object... parts) {
        var normalised = new StringBuilder(tool);
        for (var part : parts) {
            normalised.append('\u001f').append(normalise(part));
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(normalised.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String normalise(Object part) {
        if (part == null) {
            return "";
        }
        if (part instanceof List<?> list) {
            return list.isEmpty() ? "" : list.stream().map(ToolReplay::normalise).toList().toString();
        }
        if (part instanceof Object[] array) {
            return normalise(Arrays.asList(array));
        }
        var text = String.valueOf(part);
        return text.isBlank() ? "" : text;
    }

    /**
     * The earlier call to replay, or empty when there is none.
     *
     * @throws RequestIdReusedException when the requestId was used for a
     *         different call — another conversation, other content, or a call
     *         recorded before EdrakQi kept what calls carried
     */
    static Optional<ToolInvocation> sameCall(Optional<ToolInvocation> existing, String requestId,
                                             String sessionPublicId, String payloadHash) {
        if (existing.isEmpty()) {
            return existing;
        }
        var earlier = existing.get();
        if (earlier.getPayloadHash() == null) {
            throw new RequestIdReusedException("requestId \"" + requestId + "\" was already used, before EdrakQi"
                    + " recorded what a call carried, so this cannot be told apart from a different proposal."
                    + " Nothing was recorded. Choose a requestId you have never used — one per proposal"
                    + " attempt, e.g. <agent>:<session>:<turnRef>:k1.");
        }
        if (!Objects.equals(blankToNull(earlier.getSessionPublicId()), blankToNull(sessionPublicId))) {
            // The other conversation's object is not named: it belongs to
            // another conversation, with another person.
            throw new RequestIdReusedException("requestId \"" + requestId + "\" was already used in another"
                    + " conversation, so this is a different call, not a retry. Nothing was recorded."
                    + " Choose a requestId you have never used — one per proposal attempt, e.g."
                    + " <agent>:<session>:<turnRef>:k1.");
        }
        if (!earlier.getPayloadHash().equals(payloadHash)) {
            throw new RequestIdReusedException("requestId \"" + requestId + "\" was already used for "
                    + earlier.getResultPublicId() + " with different content, so this is a different call,"
                    + " not a retry. Nothing was recorded. Choose a requestId you have never used — one per"
                    + " proposal attempt, e.g. <agent>:<session>:<turnRef>:k1.");
        }
        return existing;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
