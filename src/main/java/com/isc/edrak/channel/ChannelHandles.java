package com.isc.edrak.channel;

import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Channel handles, kept only as a keyed hash (ADR-049 amendment 2, decisions 3 and 3a). A handle is the agent's own
 * stable, opaque identifier of the person it talks to (Labeeb's or Nawaar's user id), never their phone number: an
 * identifier that reads as a phone number is refused. It is HMAC-SHA256'd under {@code edrak.channel.handle-secret}
 * together with the agent it belongs to, so one agent's id never names a person to another, and the identifier itself
 * is never written to the record, the audit or the log. Codes and activation tokens are hashed plainly (SHA-256): they
 * are random and short-lived, and a hash is all that is needed to recognise one.
 */
@Component
public class ChannelHandles {

    /** The pseudonym prefix of an unlinked WhatsApp speaker. */
    public static final String WHATSAPP_PSEUDONYM = "whatsapp:";

    /** The longest identifier an agent may send. */
    static final int MAX_ID_LENGTH = 200;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final ChannelProperties properties;

    public ChannelHandles(ChannelProperties properties) {
        this.properties = properties;
    }

    public boolean enabled() {
        return properties.enabled();
    }

    /**
     * The agent's identifier as sent, stripped; null when it is blank, longer than {@value #MAX_ID_LENGTH} characters,
     * carries a control character, or reads as a phone number. Case matters: "u-7Kq" and "u-7kq" are two people.
     */
    public static String normalise(String userId) {
        if (userId == null) {
            return null;
        }
        var id = userId.strip();
        if (id.isEmpty() || id.length() > MAX_ID_LENGTH || id.chars().anyMatch(Character::isISOControl)
                || looksLikeAPhoneNumber(id)) {
            return null;
        }
        return id;
    }

    /**
     * True when the identifier is a phone number in any usual spelling: an optional "+" or "00", then 7 to 15 digits
     * (Arabic-Indic digits too) with only spaces, dashes, dots or brackets between them. WhatsApp's own wa_id is the
     * number, so it is refused here as well.
     */
    public static boolean looksLikeAPhoneNumber(String id) {
        if (id == null) {
            return false;
        }
        var s = id.strip();
        var digits = 0;
        for (var i = 0; i < s.length(); i++) {
            var c = s.charAt(i);
            if (Character.isDigit(c)) {
                digits++;
            } else if (!(c == ' ' || c == '-' || c == '.' || c == '(' || c == ')' || (c == '+' && i == 0))) {
                return false;
            }
        }
        if (s.startsWith("00")) {
            digits -= 2;
        }
        return digits >= 7 && digits <= 15;
    }

    /** Who an identifier belongs to: the agent's id, else its subject, lower-cased; the same key everywhere. */
    public static String agentKey(com.isc.edrak.security.CallerIdentity agent) {
        if (agent == null) {
            return null;
        }
        var key = agent.agentId() != null && !agent.agentId().isBlank() ? agent.agentId() : agent.subject();
        return key == null ? null : key.strip().toLowerCase(Locale.ROOT);
    }

    /**
     * The keyed hash of an agent's identifier, 64 hex characters: the agent and the identifier together, so the same
     * id from two agents is two handles. Null when the identifier is not one, the agent is unknown, or channels are
     * off.
     */
    public String hmac(String agentKey, String userId) {
        var id = normalise(userId);
        if (id == null || agentKey == null || agentKey.isBlank() || !enabled()) {
            return null;
        }
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.handleSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            var message = agentKey.strip().toLowerCase(Locale.ROOT) + "\n" + id;
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    /**
     * The short reference shown to people: the hash's first four hex characters, upper-cased. It tells two links
     * apart and says nothing about the identifier; empty when there is no hash.
     */
    public static String hint(String hmac) {
        return hmac == null || hmac.length() < 4 ? "" : hmac.substring(0, 4).toUpperCase(Locale.ROOT);
    }

    /** The stable pseudonym of an unlinked WhatsApp speaker: {@code whatsapp:} and the HMAC's first 16 hex. */
    public static String pseudonym(String hmac) {
        return hmac == null ? null : WHATSAPP_PSEUDONYM + hmac.substring(0, 16);
    }

    /** SHA-256 of a random secret (a code, a token), 64 hex characters. */
    public static String sha256(String secret) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(secret.strip().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** Six random digits. */
    public static String code() {
        return String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
    }

    /** 32 random bytes as URL-safe text. */
    public static String token() {
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Constant-time comparison of two hashes. */
    public static boolean same(String a, String b) {
        return a != null && b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
