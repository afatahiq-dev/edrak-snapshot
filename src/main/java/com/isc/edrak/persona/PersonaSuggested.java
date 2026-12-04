package com.isc.edrak.persona;

/**
 * Helix suggested a definition of a persona a held pain names (PERSONA_DEFINITION; the owner, 9 November 2026), and
 * it was filed as a PROPOSED version, EXTERNAL_AGENT at 0.5, for Labeeb, Nawaar or the console to confirm. Published
 * inside the transaction that filed it; a listener that acts on it hears it after that commits.
 *
 * @param personaRef    the persona's {@code PSN-}
 * @param personaCode   its code
 * @param version       the version Helix's suggestion was filed as
 * @param enrichmentRef the {@code ENR-} request that asked for it
 * @param painRef       the pain whose held confirmation asked for it
 * @param painVersion   that pain's version
 */
public record PersonaSuggested(String personaRef, String personaCode, long version, String enrichmentRef,
                               String painRef, long painVersion) {
}
