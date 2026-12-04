package com.isc.edrak.enrichment;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;

/**
 * Where Helix is and how EdrakQi is let in (the owner's decision of
 * 13 October 2026, "External enrichment").
 *
 * <p>Enrichment is configured when, and only when, both the product id and the
 * key are set. Neither has a default: a product id or a key in code would be a
 * secret in the repository, and a default product would send ISC's
 * experiences to whichever account it happened to name. The key is read from
 * the environment file like every other provider key and is never logged,
 * returned or written to the record; {@link #toString()} leaves it out.
 *
 * @param baseUrl   Helix's API root; default {@code https://api.helixcanvas.ai}
 * @param productId the Helix product the threads are opened under (env {@code EDRAK_HELIX_PRODUCT_ID})
 * @param apiKey    the bearer EdrakQi presents (env {@code EDRAK_HELIX_API_KEY}); a secret
 */
@ConfigurationProperties(prefix = "edrak.helix")
public record HelixProperties(String baseUrl, String productId, String apiKey) {

    static final String DEFAULT_BASE_URL = "https://api.helixcanvas.ai";

    public HelixProperties {
        baseUrl = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl.strip();
        while (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        productId = productId == null || productId.isBlank() ? null : productId.strip();
        apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey.strip();
    }

    public boolean configured() {
        return productId != null && apiKey != null;
    }

    /** Which variable is missing, by name and never by value; null when configured. */
    public String missing() {
        var names = new ArrayList<String>();
        if (productId == null) {
            names.add("EDRAK_HELIX_PRODUCT_ID");
        }
        if (apiKey == null) {
            names.add("EDRAK_HELIX_API_KEY");
        }
        return names.isEmpty() ? null
                : "Helix is not configured on this instance: " + String.join(" and ", names)
                + (names.size() == 1 ? " is" : " are") + " not set.";
    }

    /**
     * The key as a person may see it on the Connectors page (owner, 30 October 2026): its first three characters
     * and its length, enough to tell one key from another without being any part of either beyond that. A key too
     * short for three characters to be a small share of it (under {@value #HINT_SHOWS_PREFIX_FROM}) shows its
     * length only. Null when no key is set.
     */
    public KeyHint keyHint() {
        if (apiKey == null) {
            return null;
        }
        var length = apiKey.codePointCount(0, apiKey.length());
        var prefix = length < HINT_SHOWS_PREFIX_FROM ? "" : apiKey.substring(0, apiKey.offsetByCodePoints(0, 3));
        return new KeyHint(prefix, length);
    }

    /** Below this many characters a key's hint shows none of them. */
    static final int HINT_SHOWS_PREFIX_FROM = 12;

    /**
     * What may be shown of the key: at most its first three characters, and how many it has.
     *
     * @param prefix the first three characters, or empty when the key is too short to show any
     * @param length the key's length in characters
     */
    public record KeyHint(String prefix, int length) {

        /** {@code hx_… (67 characters)}. */
        @Override
        public String toString() {
            return prefix + "… (" + length + " characters)";
        }
    }

    @Override
    public String toString() {
        return "HelixProperties[baseUrl=" + baseUrl + ", productId=" + (productId == null ? "unset" : "set")
                + ", apiKey=" + (apiKey == null ? "unset" : "set") + "]";
    }
}
