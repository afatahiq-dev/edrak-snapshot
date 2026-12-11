package com.isc.edrak.ecosystem;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** One MCP server EdrakQi knows of, as registered and last discovered from the console. */
public record McpEndpoint(UUID id, String name, Kind kind, String url, Transport transport, String endpointPath,
                          AuthMode authMode, String expectedRegistryId, String notes, String createdBy,
                          Instant createdAt, Instant updatedAt, Instant addressChangedAt, Instant lastTestedAt, Boolean lastTestOk,
                          String lastTestMessage, Map<String, Object> discovery,
                          byte[] credentialEnc, Instant credentialSetAt, java.util.List<String> consultTools,
                          OAuth oauth) {

    /** The same endpoint before any OAuth client was set on it. */
    public McpEndpoint(UUID id, String name, Kind kind, String url, Transport transport, String endpointPath,
                       AuthMode authMode, String expectedRegistryId, String notes, String createdBy,
                       Instant createdAt, Instant updatedAt, Instant addressChangedAt, Instant lastTestedAt, Boolean lastTestOk,
                       String lastTestMessage, Map<String, Object> discovery,
                       byte[] credentialEnc, Instant credentialSetAt, java.util.List<String> consultTools) {
        this(id, name, kind, url, transport, endpointPath, authMode, expectedRegistryId, notes, createdBy, createdAt,
                updatedAt, addressChangedAt, lastTestedAt, lastTestOk, lastTestMessage, discovery, credentialEnc,
                credentialSetAt, consultTools, null);
    }

    /**
     * An OAuth 2.0 client EdrakQi signs in as (client credentials grant, RFC 6749 section 4.4): where it asks for a
     * token and as whom. The client secret is not here: it is the endpoint's kept credential, sealed in the vault.
     */
    public record OAuth(String tokenUrl, String clientId, String scope, String audience, UUID sharedClient,
                        String sharedName) {

        /** An endpoint's own client, shared with no other MCP. */
        public OAuth(String tokenUrl, String clientId, String scope, String audience) {
            this(tokenUrl, clientId, scope, audience, null, null);
        }

        /** Signs in as a client saved once and shared by several MCPs (V192). */
        public boolean shared() {
            return sharedClient != null;
        }
    }

    /**
     * An OAuth client saved once and used by several MCPs (owner, 11 December 2026: the same credentials reach many
     * MCPs). Its secret is sealed in the vault, never returned.
     */
    public record SharedClient(UUID id, String name, String tokenUrl, String clientId, String scope, String audience,
                               byte[] secretEnc, Instant secretSetAt, String createdBy, Instant createdAt,
                               Instant updatedAt) {
    }

    public boolean hasCredential() {
        return credentialEnc != null && credentialEnc.length > 0;
    }

    public enum Kind { LABEEB, CAPABILITY, ENTERPRISE, OTHER }

    public enum Transport { STREAMABLE_HTTP, SSE }

    /**
     * NONE; BEARER supplied at test time; CONSOLE_AGENT — EdrakQi's own agent identity exchanged from the person's
     * sign-in (same realm); CLIENT_CREDENTIALS — EdrakQi fetches its own token from the server's OAuth token URL with
     * the client id and the kept client secret, and fetches a new one before it expires.
     */
    public enum AuthMode { NONE, BEARER, CONSOLE_AGENT, CLIENT_CREDENTIALS }
}
