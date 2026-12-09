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

    public List<McpEndpoint> all() {
        return jdbc.query("SELECT * FROM mcp_endpoint ORDER BY kind, name", this::row);
    }

    public Optional<McpEndpoint> find(UUID id) {
        return jdbc.query("SELECT * FROM mcp_endpoint WHERE id = ?", this::row, id).stream().findFirst();
    }

    public Optional<McpEndpoint> findByName(String name) {
        return jdbc.query("SELECT * FROM mcp_endpoint WHERE name = ?", this::row, name).stream().findFirst();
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
                    oauth_scope = ?, oauth_audience = ?, updated_at = ? WHERE id = ?""",
                oauth.tokenUrl(), oauth.clientId(), oauth.scope(), oauth.audience(), Timestamp.from(at), id);
    }

    public void consultTools(UUID id, List<String> tools, Instant at) {
        jdbc.update("UPDATE mcp_endpoint SET consult_tools = ?::jsonb, updated_at = ? WHERE id = ?",
                json.writeValueAsString(tools), Timestamp.from(at), id);
    }

    /** The endpoints the conversation may consult: a chosen tool list, and a way in. */
    public List<McpEndpoint> consultable() {
        return jdbc.query("SELECT * FROM mcp_endpoint WHERE jsonb_array_length(consult_tools) > 0 ORDER BY kind, name", this::row);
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
        return new McpEndpoint(UUID.fromString(rs.getString("id")), rs.getString("name"),
                McpEndpoint.Kind.valueOf(rs.getString("kind")), rs.getString("url"),
                McpEndpoint.Transport.valueOf(rs.getString("transport")), rs.getString("endpoint_path"),
                McpEndpoint.AuthMode.valueOf(rs.getString("auth_mode")), rs.getString("expected_registry_id"),
                rs.getString("notes"), rs.getString("created_by"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                rs.getTimestamp("address_changed_at") == null ? rs.getTimestamp("created_at").toInstant() : rs.getTimestamp("address_changed_at").toInstant(),
                tested == null ? null : tested.toInstant(),
                ok == null ? null : (Boolean) ok, rs.getString("last_test_message"),
                discovery == null ? null : json.readValue(discovery, Map.class),
                rs.getBytes("credential_enc"), credAt == null ? null : credAt.toInstant(),
                consult == null ? List.of() : json.readValue(consult, List.class),
                rs.getString("oauth_token_url") == null ? null : new McpEndpoint.OAuth(rs.getString("oauth_token_url"),
                        rs.getString("oauth_client_id"), rs.getString("oauth_scope"), rs.getString("oauth_audience")));
    }
}
