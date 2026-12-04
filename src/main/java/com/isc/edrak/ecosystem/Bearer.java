package com.isc.edrak.ecosystem;

/**
 * A token as it was pasted, and as it must be sent.
 *
 * <p>A key copied out of a rendered table, a chat window or a terminal often
 * arrives with something invisible attached: a non-breaking space, a
 * zero-width space, a byte-order mark, a newline. {@code String.strip()}
 * removes none of those — {@code  } is not whitespace by
 * {@code Character.isWhitespace} — so the token goes over the wire one
 * character longer than the one the server issued, and the server does the
 * only thing it can: refuses it. On the console that is indistinguishable
 * from a wrong key, and it cost a day.
 *
 * <p>So: everything outside printable ASCII is removed before a token is used
 * or kept, and how many characters were removed is reported, because a person
 * who pasted 49 characters of a 48-character key deserves to be told that
 * rather than to doubt their key.
 */
public final class Bearer {

    /**
     * @param token   what to send: the pasted value with invisible characters removed
     * @param removed how many characters were dropped
     */
    public record Cleaned(String token, int removed) {

        public boolean wasDirty() {
            return removed > 0;
        }

        /** A sentence for a person, or empty when the paste was clean. */
        public String note() {
            if (removed == 0) {
                return "";
            }
            return removed == 1
                    ? " (one invisible character was removed from what was pasted — a non-breaking or zero-width space, usually from copying out of a table)"
                    : " (" + removed + " invisible characters were removed from what was pasted)";
        }
    }

    private Bearer() {
    }

    public static Cleaned clean(String raw) {
        if (raw == null) {
            return new Cleaned("", 0);
        }
        var out = new StringBuilder(raw.length());
        for (var i = 0; i < raw.length(); i++) {
            var c = raw.charAt(i);
            // A bearer is ASCII by RFC 6750; anything else came from the clipboard, not the issuer.
            if (c > 0x20 && c < 0x7F) {
                out.append(c);
            }
        }
        return new Cleaned(out.toString(), raw.length() - out.length());
    }
}
