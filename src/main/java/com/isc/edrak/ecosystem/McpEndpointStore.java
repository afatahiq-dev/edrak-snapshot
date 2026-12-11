package com.isc.edrak.ecosystem;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The MCP servers on the console's MCPs page, one {@code mcp_endpoint} row each: what a person registered, what the
 * last test discovered, the tools the conversation may consult (owner's rule, 16 September 2026; V030), the sealed
 * standing credential ({@link McpCredentialVault}) and, since ADR-105, the OAuth client it signs in as (V178). Rows
 * only: who may change one, and what a test sends, is {@link McpDirectoryService}'s.
 */
@Component
public class McpEndpointStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public McpEndpointStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** An endpoint with the shared OAuth client it signs in as, if any (V192). */
    static final String SELECT = """
            SELECT e.*, c.id AS c_id, c.name AS c_name, c.token_url AS c_token_url, c.client_id AS c_client_id,
                   c.scope AS c_scope, c.audience AS c_audience, c.secret_enc AS c_secret_enc,
                   c.secret_set_at AS c_secret_set_at
              FROM mcp_endpoint e LEFT JOIN mcp_oauth_client c ON c.id = e.oauth_client_ref
            """;

    public List<McpEndpoint> all() {
        return jdbc.query(SELECT + " ORDER BY e.kind, e.name", this::row);
    }

    public Optional<McpEndpoint> find(UUID id) {
        return jdbc.query(SELECT + " WHERE e.id = ?", this::row, id).stream().findFirst();
    }

    public Optional<McpEndpoint> findByName(String name) {
        return jdbc.query(SELECT + " WHERE e.name = ?", this::row, name).stream().findFirst();
    }

    public void insert(McpEndpoint e) {
        jdbc.update("""
                INSERT INTO mcp_endpoint (id, name, kind, url, transport, endpoint_path, auth_mode, expected_registry_id, notes,
                    created_by, created_at, updated_at, address_changed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, e.id(), e.name(), e.kind().name(), e.url(), e.transport().name(), e.endpointPath(), e.authMode().name(),
                e.expectedRegistryId(), e.notes(), e.createdBy(), Timestamp.from(e.createdAt()), Timestamp.from(e.updatedAt()),
                Timestamp.from(e.addressChangedAt()));
    }

    public void update(McpEndpoint e) {
        jdbc.update("""
                UPDATE mcp_endpoint SET name = ?, kind = ?, url = ?, transport = ?, endpoint_path = ?, auth_mode = ?,
                    expected_registry_id = ?, notes = ?, updated_at = ?, address_changed_at = ?,
                    last_tested_at = ?, last_test_ok = ?, last_test_message = ?, discovery = ?::jsonb WHERE id = ?
                """, e.name(), e.kind().name(), e.url(), e.transport().name(), e.endpointPath(), e.authMode().name(),
                e.expectedRegistryId(), e.notes(), Timestamp.from(e.updatedAt()), Timestamp.from(e.addressChangedAt()),
                e.lastTestedAt() == null ? null : Timestamp.from(e.lastTestedAt()), e.lastTestOk(), e.lastTestMessage(),
                e.discovery() == null ? null : json.writeValueAsString(e.discovery()), e.id());
    }

    public void recordTest(UUID id, Instant at, boolean ok, String message, Map<String, Object> discovery) {
        jdbc.update("UPDATE mcp_endpoint SET last_tested_at = ?, last_test_ok = ?, last_test_message = ?, "
                        + "discovery = COALESCE(?::jsonb, discovery), updated_at = ? WHERE id = ?",
                Timestamp.from(at), ok, message, discovery == null ? null : json.writeValueAsString(discovery),
                Timestamp.from(at), id);
    }

    public void keepCredential(UUID id, byte[] sealed, Instant at) {
        jdbc.update("UPDATE mcp_endpoint SET credential_enc = ?, credential_set_at = ?, updated_at = ? WHERE id = ?",
                sealed, sealed == null ? null : Timestamp.from(at), Timestamp.from(at), id);
    }

    /** Where EdrakQi asks for a token and as whom; the endpoint signs in as that client from now on. */
    public void oauth(UUID id, McpEndpoint.OAuth oauth, Instant at) {
        jdbc.update("""
                UPDATE mcp_endpoint SET auth_mode = 'CLIENT_CREDENTIALS', oauth_token_url = ?, oauth_client_id = ?,
                    oauth_scope = ?, oauth_audience = ?, oauth_client_ref = NULL, updated_at = ? WHERE id = ?""",
                oauth.tokenUrl(), oauth.clientId(), oauth.scope(), oauth.audience(), Timestamp.from(at), id);
    }

    /**
     * The endpoint signs in as a shared client from now on; a scope or audience given here is asked for in place of
     * the client's. Its own client and its own kept secret are cleared: the shared client's secret is the one used.
     */
    public void useShared(UUID id, UUID client, String scope, String audience, Instant at) {
        jdbc.update("""
                UPDATE mcp_endpoint SET auth_mode = 'CLIENT_CREDENTIALS', oauth_client_ref = ?, oauth_token_url = NULL,
                    oauth_client_id = NULL, oauth_scope = ?, oauth_audience = ?, credential_enc = NULL,
                    credential_set_at = NULL, updated_at = ? WHERE id = ?""",
                client, scope, audience, Timestamp.from(at), id);
    }

    /** The endpoint no longer signs in as the shared client. */
    public void leaveShared(UUID id, Instant at) {
        jdbc.update("UPDATE mcp_endpoint SET oauth_client_ref = NULL, oauth_scope = NULL, oauth_audience = NULL, "
                + "updated_at = ? WHERE id = ?", Timestamp.from(at), id);
    }

    // ── shared OAuth clients (V192) ──

    public List<McpEndpoint.SharedClient> sharedClients() {
        return jdbc.query("SELECT * FROM mcp_oauth_client ORDER BY name", this::shared);
    }

    public Optional<McpEndpoint.SharedClient> sharedClient(UUID id) {
        return jdbc.query("SELECT * FROM mcp_oauth_client WHERE id = ?", this::shared, id).stream().findFirst();
    }

    public Optional<McpEndpoint.SharedClient> sharedClientByName(String name) {
        return jdbc.query("SELECT * FROM mcp_oauth_client WHERE name = ?", this::shared, name).stream().findFirst();
    }

    public void insertShared(McpEndpoint.SharedClient c) {
        jdbc.update("""
                INSERT INTO mcp_oauth_client (id, name, token_url, client_id, scope, audience, secret_enc, secret_set_at,
                    created_by, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                c.id(), c.name(), c.tokenUrl(), c.clientId(), c.scope(), c.audience(), c.secretEnc(),
                Timestamp.from(c.secretSetAt()), c.createdBy(), Timestamp.from(c.createdAt()),
                Timestamp.from(c.updatedAt()));
    }

    public void updateShared(McpEndpoint.SharedClient c) {
        jdbc.update("""
                UPDATE mcp_oauth_client SET name = ?, token_url = ?, client_id = ?, scope = ?, audience = ?,
                    secret_enc = ?, secret_set_at = ?, updated_at = ? WHERE id = ?""",
                c.name(), c.tokenUrl(), c.clientId(), c.scope(), c.audience(), c.secretEnc(),
                Timestamp.from(c.secretSetAt()), Timestamp.from(c.updatedAt()), c.id());
    }

    public void deleteShared(UUID id) {
        jdbc.update("DELETE FROM mcp_oauth_client WHERE id = ?", id);
    }

    /** The MCPs that sign in as a shared client, by name. */
    public List<McpEndpoint> usingShared(UUID client) {
        return jdbc.query(SELECT + " WHERE e.oauth_client_ref = ? ORDER BY e.name", this::row, client);
    }

    private McpEndpoint.SharedClient shared(ResultSet rs, int i) throws SQLException {
        return new McpEndpoint.SharedClient(UUID.fromString(rs.getString("id")), rs.getString("name"),
                rs.getString("token_url"), rs.getString("client_id"), rs.getString("scope"), rs.getString("audience"),
                rs.getBytes("secret_enc"), rs.getTimestamp("secret_set_at").toInstant(), rs.getString("created_by"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant());
    }

    public void consultTools(UUID id, List<String> tools, Instant at) {
        jdbc.update("UPDATE mcp_endpoint SET consult_tools = ?::jsonb, updated_at = ? WHERE id = ?",
                json.writeValueAsString(tools), Timestamp.from(at), id);
    }

    /** The endpoints the conversation may consult: a chosen tool list, and a way in. */
    public List<McpEndpoint> consultable() {
        return jdbc.query(SELECT + " WHERE jsonb_array_length(e.consult_tools) > 0 ORDER BY e.kind, e.name", this::row);
    }

    public void delete(UUID id) {
        jdbc.update("DELETE FROM mcp_endpoint WHERE id = ?", id);
    }

    @SuppressWarnings("unchecked")
    private McpEndpoint row(ResultSet rs, int i) throws SQLException {
        var discovery = rs.getString("discovery");
        var consult = rs.getString("consult_tools");
        var credAt = rs.getTimestamp("credential_set_at");
        var tested = rs.getTimestamp("last_tested_at");
        var ok = rs.getObject("last_test_ok");
        var authMode = McpEndpoint.AuthMode.valueOf(rs.getString("auth_mode"));
        var sharedId = rs.getString("c_id");
        // Signing in as a shared client: its token URL, its id and its secret; this MCP's scope and audience, when it
        // names its own, in place of the client's. Only while the MCP signs in as an OAuth client: a bearer kept for
        // another mode stays the MCP's own.
        var viaShared = sharedId != null && authMode == McpEndpoint.AuthMode.CLIENT_CREDENTIALS;
        McpEndpoint.OAuth oauth;
        if (sharedId != null) {
            oauth = new McpEndpoint.OAuth(rs.getString("c_token_url"), rs.getString("c_client_id"),
                    firstOf(rs.getString("oauth_scope"), rs.getString("c_scope")),
                    firstOf(rs.getString("oauth_audience"), rs.getString("c_audience")),
                    UUID.fromString(sharedId), rs.getString("c_name"));
        } else {
            oauth = rs.getString("oauth_token_url") == null ? null : new McpEndpoint.OAuth(rs.getString("oauth_token_url"),
                    rs.getString("oauth_client_id"), rs.getString("oauth_scope"), rs.getString("oauth_audience"));
        }
        if (viaShared) {
            credAt = rs.getTimestamp("c_secret_set_at");
        }
        return new McpEndpoint(UUID.fromString(rs.getString("id")), rs.getString("name"),
                McpEndpoint.Kind.valueOf(rs.getString("kind")), rs.getString("url"),
                McpEndpoint.Transport.valueOf(rs.getString("transport")), rs.getString("endpoint_path"),
                authMode, rs.getString("expected_registry_id"),
                rs.getString("notes"), rs.getString("created_by"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getTimestamp("address_changed_at") == null ? rs.getTimestamp("created_at").toInstant() : rs.getTimestamp("address_changed_at").toInstant(),
                tested == null ? null : tested.toInstant(),
                ok == null ? null : (Boolean) ok, rs.getString("last_test_message"),
                discovery == null ? null : json.readValue(discovery, Map.class),
                viaShared ? rs.getBytes("c_secret_enc") : rs.getBytes("credential_enc"),
                credAt == null ? null : credAt.toInstant(),
                consult == null ? List.of() : json.readValue(consult, List.class), oauth);
    }

    private static String firstOf(String own, String shared) {
        return own != null && !own.isBlank() ? own : shared;
    }
}
