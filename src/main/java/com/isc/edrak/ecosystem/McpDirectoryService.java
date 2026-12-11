package com.isc.edrak.ecosystem;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.io.IOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.InetAddress;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.Flow;
import java.util.regex.Pattern;
import com.isc.edrak.capabilitycontext.CapabilityReferenceRepository;
import com.isc.edrak.access.ChatAgentCredentials;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The directory of MCPs EdrakQi lives among, and the console's way of
 * testing one: connect, read what the server says about itself, list its
 * tools, resources and prompts, and — as a person's deliberate act — call a
 * tool. Nothing here is cognition and nothing here is EdrakQi acting: the
 * caller is the person at the console, under their own scope, audited.
 *
 * <p>A token typed for one test is used for that call and forgotten. A
 * standing credential is kept only when a person sets one so the conversation
 * may consult the server (owner's rule, 16 September 2026; V030), sealed at
 * rest by {@link McpCredentialVault} under a key that lives only in the
 * environment, or replaced by the server signing in as an OAuth client
 * (ADR-105; V178). A test signs in by the endpoint's mode: as EdrakQi's own
 * agent identity, with a fresh OAuth client token, else with the token typed,
 * else with the kept credential.
 */
@Service
public class McpDirectoryService {

    private static final Logger log = LoggerFactory.getLogger(McpDirectoryService.class);
    static final String OBJECT_TYPE = "MCP_ENDPOINT";
    /** Who is calling, so the enterprise can tell this service from a test. */
    static final String CLIENT_VERSION = "0.1.0";
    static final String USER_AGENT = "edrakqi/" + CLIENT_VERSION;

    private final McpEndpointStore store;
    private final McpCredentialVault vault;
    private final ChatAgentCredentials credentials;
    private final CapabilityReferenceRepository capabilities;
    private final AuditService audit;
    private final Clock clock;
    private final ConsultPolicy policy;
    private final OAuthClientTokens oauthTokens;

    /** Development and tests only: a loopback MCP (this very process) may be registered. Never in a deployed profile. */
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.wire.WireTap> wire;
    private final boolean allowLoopback;
    /** The record and its audit row are written together; the network call never holds a transaction open. */
    private final TransactionTemplate tx;

    public McpDirectoryService(McpEndpointStore store, McpCredentialVault vault, ChatAgentCredentials credentials, CapabilityReferenceRepository capabilities,
                               AuditService audit, Clock clock, ConsultPolicy policy, PlatformTransactionManager transactions,
                               org.springframework.beans.factory.ObjectProvider<com.isc.edrak.wire.WireTap> wire,
                               @org.springframework.beans.factory.annotation.Value("${edrak.console.mcps.allow-loopback:false}") boolean allowLoopback,
                               OAuthClientTokens oauthTokens) {
        this.oauthTokens = oauthTokens;
        this.store = store;
        this.vault = vault;
        this.credentials = credentials;
        this.capabilities = capabilities;
        this.audit = audit;
        this.clock = clock;
        this.policy = policy;
        this.tx = new TransactionTemplate(transactions);
        this.wire = wire;
        this.allowLoopback = allowLoopback;
    }

    public record Registration(String name, McpEndpoint.Kind kind, String url, McpEndpoint.Transport transport,
                               String endpointPath, McpEndpoint.AuthMode authMode, String expectedRegistryId, String notes) {
    }

    /** What EdrakQi's own register says about a discovered capability: identified itself, or not yet. */
    public record Identification(boolean identified, String registryId, String publicId, String name) {
    }

    public List<McpEndpoint> all(CallerIdentity caller) {
        requireRead(caller);
        return store.all();
    }

    public McpEndpoint require(UUID id, CallerIdentity caller) {
        requireRead(caller);
        return store.find(id).orElseThrow(() -> new McpEndpointNotFoundException(id));
    }

    public McpEndpoint register(Registration r, CallerIdentity caller) {
        requireValidate(caller);
        var url = normalise(r.url(), allowLoopback);
        store.findByName(r.name().strip()).ifPresent(existing -> {
            throw new IllegalArgumentException("An MCP named '" + r.name().strip() + "' is already registered.");
        });
        var now = clock.instant();
        var e = new McpEndpoint(UUID.randomUUID(), r.name().strip(), r.kind(), url, r.transport(),
                wholePath(r.url(), r.transport(), r.endpointPath()), r.authMode() == null ? McpEndpoint.AuthMode.NONE : r.authMode(),
                blankToNull(r.expectedRegistryId()), blankToNull(r.notes()), caller.subject(), now, now, now,
                null, null, null, null, null, null, List.of());
        tx.executeWithoutResult(status -> {
            store.insert(e);
            audit.recordAllowed(caller, "MCP_REGISTER", OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null,
                    Map.of("kind", e.kind().name(), "url", e.url(), "transport", e.transport().name()));
        });
        return e;
    }

    public McpEndpoint update(UUID id, Registration r, CallerIdentity caller) {
        requireValidate(caller);
        var old = store.find(id).orElseThrow(() -> new McpEndpointNotFoundException(id));
        var url = normalise(r.url(), allowLoopback);
        var path = wholePath(r.url(), r.transport(), r.endpointPath());
        var authMode = r.authMode() == null ? McpEndpoint.AuthMode.NONE : r.authMode();
        // An agent that moved house has not been tested where it lives now. Keep
        // what the person decided — the consult list and the kept credential —
        // and drop what only the old address could vouch for, so the card never
        // shows "connected, 17 tools" about somewhere it has not been.
        var moved = !url.equals(old.url()) || !java.util.Objects.equals(path, old.endpointPath())
                || r.transport() != old.transport() || authMode != old.authMode();
        var now = clock.instant();
        var e = new McpEndpoint(old.id(), r.name().strip(), r.kind(), url, r.transport(),
                path, authMode,
                blankToNull(r.expectedRegistryId()), blankToNull(r.notes()), old.createdBy(), old.createdAt(), now,
                moved ? now : old.addressChangedAt(),
                moved ? null : old.lastTestedAt(), moved ? null : old.lastTestOk(),
                moved ? "Moved; not tested at this address yet." : old.lastTestMessage(),
                moved ? null : old.discovery(),
                old.credentialEnc(), old.credentialSetAt(), old.consultTools(), old.oauth());
        drop(id);
        oauthTokens.forget(id);
        tx.executeWithoutResult(status -> {
            store.update(e);
            audit.recordAllowed(caller, "MCP_UPDATE", OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null,
                    Map.of("url", e.url(), "moved", String.valueOf(moved)));
        });
        return e;
    }

    public void delete(UUID id, CallerIdentity caller) {
        requireValidate(caller);
        var e = store.find(id).orElseThrow(() -> new McpEndpointNotFoundException(id));
        drop(id);
        tx.executeWithoutResult(status -> {
            store.delete(id);
            audit.recordAllowed(caller, "MCP_DELETE", OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null, Map.of());
        });
    }

    /**
     * Connect, initialise, and read everything the server offers. The result
     * is kept as the endpoint's discovery snapshot; the bearer is not.
     */
    public McpEndpoint discover(UUID id, String bearer, CallerIdentity caller) {
        requireValidate(caller);
        var e = store.find(id).orElseThrow(() -> new McpEndpointNotFoundException(id));
        var at = clock.instant();
        var began = System.nanoTime();
        McpSyncClient client = null;
        ChatAgentCredentials.Credential issued = null;
        // Which credential this test used, so a refusal says whose token was refused.
        var which = "no credential";
        try {
            if (e.authMode() == McpEndpoint.AuthMode.CONSOLE_AGENT) {
                issued = credentials.issue("mcp-test-" + e.id(), caller, "MCP directory test of " + e.name());
                bearer = issued.token();
                which = "EdrakQi's own agent identity";
            } else if (e.authMode() == McpEndpoint.AuthMode.CLIENT_CREDENTIALS) {
                // A test is asked with a fresh token: the one held may be what is wrong.
                oauthTokens.forget(e.id());
                which = "a token fetched from " + (e.oauth() == null ? "no token URL" : e.oauth().tokenUrl())
                        + " as client " + (e.oauth() == null ? "?" : e.oauth().clientId());
                bearer = clientToken(e);
            } else if (bearer != null && !bearer.isBlank()) {
                var cleaned = Bearer.clean(bearer);
                bearer = cleaned.token();
                which = "the token typed for this test, " + fingerprint(bearer) + cleaned.note();
            } else if (e.hasCredential()) {
                bearer = vault.open(e.credentialEnc());
                which = "the credential kept on " + (e.credentialSetAt() == null ? "an earlier day"
                        : e.credentialSetAt().toString().substring(0, 10)) + ", " + fingerprint(bearer)
                        + (e.credentialSetAt() != null && e.credentialSetAt().isBefore(e.addressChangedAt())
                           ? ", which was saved for the previous address" : "");
            }
            client = connect(e, bearer);
            var snapshot = new LinkedHashMap<String, Object>();
            var info = client.getServerInfo();
            snapshot.put("server", info == null ? Map.of() : Map.of(
                    "name", nz(info.name()), "title", nz(info.title()), "version", nz(info.version())));
            snapshot.put("instructions", nz(client.getServerInstructions()));
            var caps = client.getServerCapabilities();
            snapshot.put("capabilities", caps == null ? Map.of() : Map.of(
                    "tools", caps.tools() != null, "resources", caps.resources() != null,
                    "prompts", caps.prompts() != null, "logging", caps.logging() != null,
                    "completions", caps.completions() != null));
            var tools = new ArrayList<Map<String, Object>>();
            for (var t : client.listTools().tools()) {
                var m = new LinkedHashMap<String, Object>();
                m.put("name", t.name());
                m.put("title", nz(t.title()));
                m.put("description", nz(t.description()));
                m.put("inputSchema", t.inputSchema() == null ? Map.of() : t.inputSchema());
                tools.add(m);
            }
            snapshot.put("tools", tools);
            snapshot.put("resources", listResources(client));
            snapshot.put("prompts", listPrompts(client));
            snapshot.put("discoveredAt", at.toString());
            var message = "Connected: " + (info == null ? "server" : nz(info.name()) + " " + nz(info.version()))
                    + " — " + tools.size() + " tool(s)";
            var serverName = info == null ? "" : nz(info.name());
            // A discovery is a conversation with the endpoint too - initialise
            // and three listings - and what it answered is what EdrakQi then
            // believes the endpoint can do. Never the credential it was asked
            // with: that is a header, and which one is said by kind only.
            onTheWire(DISCOVER, discoveryAsked(e), asText(snapshot), e.name(), caller,
                    com.isc.edrak.wire.WireTap.Outcome.ANSWERED, null, began);
            tx.executeWithoutResult(status -> {
                store.recordTest(id, at, true, message, snapshot);
                audit.recordAllowed(caller, "MCP_DISCOVER", OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null,
                        Map.of("tools", tools.size(), "server", serverName));
            });
        } catch (RuntimeException failure) {
            var root = rootMessage(failure, e.url());
            var used = which; // a copy the lambda below may close over
            var advice = e.authMode() == McpEndpoint.AuthMode.CLIENT_CREDENTIALS
                    ? (root.toLowerCase().contains("token url") ? "" : root.toLowerCase().contains("auth")
                       ? ". The token was fetched, and this MCP refused it: check with its team that client "
                         + (e.oauth() == null ? "?" : e.oauth().clientId()) + " may use it, and the scope or audience it needs."
                       : "")
                    : !root.toLowerCase().contains("auth") ? ""
                    : e.authMode() == McpEndpoint.AuthMode.CONSOLE_AGENT
                      ? ". This endpoint is set to present EdrakQi's own identity, so no key was sent. If the server expects one, "
                        + "press \"Use a bearer token here\" and paste it."
                      : e.authMode() == McpEndpoint.AuthMode.NONE
                        ? ". This endpoint is set to need no authentication, so nothing was sent. If the server expects a key, "
                          + "press \"Use a bearer token here\" and paste it."
                        : ". Paste the token for this address in the box beside the button, test again, then keep it.";
            var message = "Could not discover: " + root + " — tried with " + used + advice;
            log.info("MCP {} discovery failed: {}", e.name(), message);
            onTheWire(DISCOVER, discoveryAsked(e), null, e.name(), caller,
                    com.isc.edrak.wire.WireTap.Outcome.FAILED, root, began);
            tx.executeWithoutResult(status -> {
                store.recordTest(id, at, false, message, null);
                audit.recordAllowed(caller, "MCP_DISCOVER", OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null, Map.of("failure", message));
            });
        } finally {
            if (client != null) {
                try {
                    client.close();
                } catch (RuntimeException ignored) {
                    // the connection is a courtesy
                }
            }
            if (issued != null) {
                credentials.revoke(issued, "MCP directory test finished", caller);
            }
        }
        return store.find(id).orElseThrow();
    }

    public record CallResult(boolean ok, boolean isError, String text, Object structured) {
    }

    /** A person tries one tool of a registered MCP. Their act, audited; nothing EdrakQi keeps. */
    public CallResult call(UUID id, String tool, Map<String, Object> input, String bearer, CallerIdentity caller) {
        requireValidate(caller);
        var e = store.find(id).orElseThrow(() -> new McpEndpointNotFoundException(id));
        var began = System.nanoTime();
        McpSyncClient client = null;
        ChatAgentCredentials.Credential issued = null;
        try {
            if (e.authMode() == McpEndpoint.AuthMode.CONSOLE_AGENT) {
                issued = credentials.issue("mcp-test-" + e.id(), caller, "MCP directory call of " + tool + " on " + e.name());
                bearer = issued.token();
            } else if (e.authMode() == McpEndpoint.AuthMode.CLIENT_CREDENTIALS) {
                bearer = clientToken(e);
            } else if ((bearer == null || bearer.isBlank()) && e.hasCredential()) {
                bearer = vault.open(e.credentialEnc());
            }
            client = connect(e, bearer);
            var result = client.callTool(new McpSchema.CallToolRequest(tool, input == null ? Map.of() : input));
            var text = new StringBuilder();
            for (var c : result.content() == null ? List.<McpSchema.Content>of() : result.content()) {
                if (c instanceof McpSchema.TextContent tc) {
                    text.append(tc.text()).append('\n');
                } else {
                    text.append(c).append('\n');
                }
            }
            var isError = Boolean.TRUE.equals(result.isError());
            tx.executeWithoutResult(status -> audit.recordAllowed(caller, "MCP_CALL", OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null,
                    Map.of("tool", tool, "isError", isError)));
            // A person's try of a tool is still EdrakQi asking another agent,
            // and heard the same way as a consult.
            onTheWire(tool, input, text.toString().strip(), e.name(), caller,
                    isError ? com.isc.edrak.wire.WireTap.Outcome.REFUSED
                            : com.isc.edrak.wire.WireTap.Outcome.ANSWERED,
                    null, began);
            return new CallResult(true, Boolean.TRUE.equals(result.isError()), text.toString().strip(), result.structuredContent());
        } catch (RuntimeException failure) {
            var why = rootMessage(failure, e.url());
            tx.executeWithoutResult(status -> audit.recordAllowed(caller, "MCP_CALL", OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null,
                    Map.of("tool", tool, "failure", why)));
            onTheWire(tool, input, null, e.name(), caller, com.isc.edrak.wire.WireTap.Outcome.FAILED, why, began);
            return new CallResult(false, true, "Call failed: " + why, null);
        } finally {
            if (client != null) {
                try {
                    client.close();
                } catch (RuntimeException ignored) {
                    // nothing to keep
                }
            }
            if (issued != null) {
                credentials.revoke(issued, "MCP directory call finished", caller);
            }
        }
    }

    // ── EdrakQi talks to Labeeb: a kept credential and a chosen tool list ──

    public boolean vaultAvailable() {
        return vault.available();
    }

    /** Keeps a bearer for EdrakQi's own calls to this MCP — sealed under the environment's key; never returned by any API. */
    public McpEndpoint keepCredential(UUID id, String bearer, CallerIdentity caller) {
        requireValidate(caller);
        var e = store.find(id).orElseThrow(() -> new McpEndpointNotFoundException(id));
        if (bearer == null || bearer.isBlank()) {
            throw new IllegalArgumentException("A bearer is required to keep.");
        }
        // Clean before sealing: a credential kept with an invisible character in it
        // is refused for ever afterwards, and nothing on the console would say why.
        var sealed = vault.seal(Bearer.clean(bearer).token());
        var at = clock.instant();
        drop(id);
        tx.executeWithoutResult(status -> {
            store.keepCredential(id, sealed, at);
            audit.recordAllowed(caller, "MCP_CREDENTIAL_KEPT", OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null, Map.of());
        });
        return store.find(id).orElseThrow();
    }

    /**
     * What a person sets for an MCP EdrakQi signs in to as an OAuth client; a blank secret keeps the one kept. With
     * {@code sharedClient}, the MCP signs in as that saved client instead, and only scope and audience are read: when
     * given, they are asked for in place of the client's.
     */
    public record OAuthClient(String tokenUrl, String clientId, String clientSecret, String scope, String audience,
                              UUID sharedClient) {

        public OAuthClient(String tokenUrl, String clientId, String clientSecret, String scope, String audience) {
            this(tokenUrl, clientId, clientSecret, scope, audience, null);
        }
    }

    /**
     * Sets the OAuth client EdrakQi signs in to this MCP as (client credentials grant): its token URL, client id,
     * scope and audience on the record; its secret sealed in the vault as the endpoint's kept credential, never
     * returned. From now on EdrakQi fetches its own token, and a new one before it expires.
     */
    public McpEndpoint oauthClient(UUID id, OAuthClient c, CallerIdentity caller) {
        requireValidate(caller);
        var e = store.find(id).orElseThrow(() -> new McpEndpointNotFoundException(id));
        requireVault();
        if (c.sharedClient() != null) {
            return useShared(e, c, caller);
        }
        var tokenUrl = oauthTokens.checkTokenUrl(c.tokenUrl());
        if (c.clientId() == null || c.clientId().isBlank()) {
            throw new IllegalArgumentException("The OAuth client id is required.");
        }
        oauthTokens.checkScope(tokenUrl, c.scope());
        var secret = c.clientSecret() == null ? "" : c.clientSecret().strip();
        var ownSecretKept = e.hasCredential() && e.authMode() == McpEndpoint.AuthMode.CLIENT_CREDENTIALS
                && (e.oauth() == null || !e.oauth().shared());
        if (secret.isEmpty() && !ownSecretKept) {
            throw new IllegalArgumentException("The OAuth client secret is required.");
        }
        var sealed = secret.isEmpty() ? null : vault.seal(secret);
        var oauth = new McpEndpoint.OAuth(tokenUrl, c.clientId().strip(), blankToNull(c.scope()), blankToNull(c.audience()));
        var at = clock.instant();
        drop(id);
        oauthTokens.forget(id);
        tx.executeWithoutResult(status -> {
            store.oauth(id, oauth, at);
            if (sealed != null) {
                store.keepCredential(id, sealed, at);
            }
            var detail = new LinkedHashMap<String, Object>();
            detail.put("tokenUrl", tokenUrl);
            detail.put("clientId", oauth.clientId());
            detail.put("secretChanged", sealed != null);
            audit.recordAllowed(caller, "MCP_OAUTH_CLIENT_SET", OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null, detail);
        });
        return store.find(id).orElseThrow();
    }

    /** Whether an OAuth client could be set as given: a token URL EdrakQi may send a secret to, an id, a secret. */
    public void checkOAuthClient(OAuthClient c) {
        requireVault();
        if (c.sharedClient() != null) {
            store.sharedClient(c.sharedClient()).orElseThrow(() -> new IllegalArgumentException(
                    "No shared OAuth client " + c.sharedClient() + "."));
            return;
        }
        oauthTokens.checkTokenUrl(c.tokenUrl());
        if (c.clientId() == null || c.clientId().isBlank()) {
            throw new IllegalArgumentException("The OAuth client id is required.");
        }
        if (c.clientSecret() == null || c.clientSecret().isBlank()) {
            throw new IllegalArgumentException("The OAuth client secret is required.");
        }
        oauthTokens.checkScope(c.tokenUrl(), c.scope());
    }

    // ── one OAuth client, many MCPs (owner, 11 December 2026; V192) ──

    static final String SHARED_TYPE = "MCP_OAUTH_CLIENT";

    /** What a person saves as a shared OAuth client; a blank secret keeps the one kept. */
    public record SharedClientRequest(String name, String tokenUrl, String clientId, String clientSecret, String scope,
                                      String audience) {
    }

    /** A shared client as the directory shows it: whether a secret is kept, never the secret; who uses it. */
    public record SharedClientView(UUID id, String name, String tokenUrl, String clientId, String scope,
                                   String audience, boolean secretKept, String secretSetAt, String createdBy,
                                   String updatedAt, List<String> usedBy) {
    }

    public List<SharedClientView> sharedClients(CallerIdentity caller) {
        requireRead(caller);
        return store.sharedClients().stream().map(this::view).toList();
    }

    public SharedClientView sharedClient(UUID id, CallerIdentity caller) {
        requireRead(caller);
        return view(requireShared(id));
    }

    /**
     * Saves an OAuth client once, for every MCP that signs in with the same credentials. With {@code id}, changes it:
     * every MCP that uses it signs in with the change at its next call.
     */
    public SharedClientView saveSharedClient(UUID id, SharedClientRequest r, CallerIdentity caller) {
        requireValidate(caller);
        requireVault();
        var name = r.name() == null ? "" : r.name().strip();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("The shared OAuth client needs a name, for example \"Qi Microsoft "
                    + "Entra\".");
        }
        if (name.length() > 160) {
            throw new IllegalArgumentException("The shared OAuth client's name holds 160 characters at most.");
        }
        var tokenUrl = oauthTokens.checkTokenUrl(r.tokenUrl());
        if (r.clientId() == null || r.clientId().isBlank()) {
            throw new IllegalArgumentException("The OAuth client id is required.");
        }
        oauthTokens.checkScope(tokenUrl, r.scope());
        var old = id == null ? null : requireShared(id);
        store.sharedClientByName(name).filter(other -> old == null || !other.id().equals(old.id())).ifPresent(other -> {
            throw new IllegalArgumentException("A shared OAuth client named '" + name + "' is already saved.");
        });
        var secret = r.clientSecret() == null ? "" : r.clientSecret().strip();
        if (secret.isEmpty() && old == null) {
            throw new IllegalArgumentException("The OAuth client secret is required.");
        }
        var now = clock.instant();
        var saved = new McpEndpoint.SharedClient(old == null ? UUID.randomUUID() : old.id(), name, tokenUrl,
                r.clientId().strip(), blankToNull(r.scope()), blankToNull(r.audience()),
                secret.isEmpty() ? old.secretEnc() : vault.seal(secret), secret.isEmpty() ? old.secretSetAt() : now,
                old == null ? caller.subject() : old.createdBy(), old == null ? now : old.createdAt(), now);
        if (old != null) {
            forgetTokens(old.id());
        }
        tx.executeWithoutResult(status -> {
            if (old == null) {
                store.insertShared(saved);
            } else {
                store.updateShared(saved);
            }
            var detail = new LinkedHashMap<String, Object>();
            detail.put("name", name);
            detail.put("tokenUrl", tokenUrl);
            detail.put("clientId", saved.clientId());
            detail.put("secretChanged", !secret.isEmpty());
            audit.recordAllowed(caller, old == null ? "MCP_OAUTH_SHARED_SAVED" : "MCP_OAUTH_SHARED_CHANGED",
                    SHARED_TYPE, saved.id(), auditRef(name), null, detail);
        });
        return view(store.sharedClient(saved.id()).orElseThrow());
    }

    /** Deletes a shared client no MCP signs in as; one still in use is refused, naming the MCPs. */
    public void deleteSharedClient(UUID id, CallerIdentity caller) {
        requireValidate(caller);
        var c = requireShared(id);
        var using = store.usingShared(id);
        if (!using.isEmpty()) {
            throw new IllegalArgumentException("The shared OAuth client '" + c.name() + "' is used by "
                    + String.join(", ", using.stream().map(McpEndpoint::name).toList())
                    + ": give them another client first.");
        }
        tx.executeWithoutResult(status -> {
            store.deleteShared(id);
            audit.recordAllowed(caller, "MCP_OAUTH_SHARED_DELETED", SHARED_TYPE, id, auditRef(c.name()), null,
                    Map.of("name", c.name()));
        });
    }

    private McpEndpoint useShared(McpEndpoint e, OAuthClient c, CallerIdentity caller) {
        var shared = requireShared(c.sharedClient());
        var scope = blankToNull(c.scope());
        oauthTokens.checkScope(shared.tokenUrl(), scope == null ? shared.scope() : scope);
        var at = clock.instant();
        drop(e.id());
        oauthTokens.forget(e.id());
        tx.executeWithoutResult(status -> {
            store.useShared(e.id(), shared.id(), scope, blankToNull(c.audience()), at);
            var detail = new LinkedHashMap<String, Object>();
            detail.put("sharedClient", shared.name());
            detail.put("clientId", shared.clientId());
            if (scope != null) {
                detail.put("scope", scope);
            }
            audit.recordAllowed(caller, "MCP_OAUTH_CLIENT_SET", OBJECT_TYPE, e.id(), auditRef(e.name()), null, detail);
        });
        return store.find(e.id()).orElseThrow();
    }

    private McpEndpoint.SharedClient requireShared(UUID id) {
        if (id == null) {
            throw new IllegalArgumentException("Which shared OAuth client?");
        }
        return store.sharedClient(id).orElseThrow(() -> new IllegalArgumentException(
                "No shared OAuth client " + id + "."));
    }

    /** A changed client: every MCP that signs in as it asks for a new token and opens a new connection. */
    private void forgetTokens(UUID sharedClient) {
        for (var e : store.usingShared(sharedClient)) {
            drop(e.id());
            oauthTokens.forget(e.id());
        }
    }

    private SharedClientView view(McpEndpoint.SharedClient c) {
        return new SharedClientView(c.id(), c.name(), c.tokenUrl(), c.clientId(), c.scope(), c.audience(),
                c.secretEnc() != null && c.secretEnc().length > 0, c.secretSetAt().toString(), c.createdBy(),
                c.updatedAt().toString(), store.usingShared(c.id()).stream().map(McpEndpoint::name).toList());
    }

    /**
     * The MCP's name as an audit row's object ref, which holds 32 characters: the name a person typed may hold 160, and
     * a longer one failed the registration itself (22 November 2026). The row's object id is the endpoint's own id.
     */
    static String auditRef(String name) {
        return name == null || name.length() <= 32 ? name : name.substring(0, 31) + "…";
    }

    private void requireVault() {
        if (!vault.available()) {
            throw new IllegalStateException("This instance cannot keep a client secret: its vault key "
                    + "(EDRAK_MCP_SECRETS_KEY) is not set.");
        }
    }

    /** A token for an MCP EdrakQi signs in to as an OAuth client: held, or fetched now with the kept secret. */
    private String clientToken(McpEndpoint e) {
        if (!e.hasCredential()) {
            throw new IllegalStateException("No client secret is kept for " + e.name() + ": set the OAuth client on "
                    + "the MCPs page.");
        }
        return oauthTokens.token(e.id(), e.oauth(), vault.open(e.credentialEnc()));
    }

    public McpEndpoint forgetCredential(UUID id, CallerIdentity caller) {
        requireValidate(caller);
        var e = store.find(id).orElseThrow(() -> new McpEndpointNotFoundException(id));
        var at = clock.instant();
        drop(id);
        oauthTokens.forget(id);
        tx.executeWithoutResult(status -> {
            if (e.oauth() != null && e.oauth().shared()) {
                // The shared client's secret is not this MCP's to forget: the MCP stops signing in as it.
                store.leaveShared(id, at);
            }
            store.keepCredential(id, null, at);
            audit.recordAllowed(caller, "MCP_CREDENTIAL_FORGOTTEN", OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null, Map.of());
        });
        return store.find(id).orElseThrow();
    }

    /** Which of the server's tools the conversation may use — a person's choice, from the discovered list. */
    public McpEndpoint consultTools(UUID id, List<String> tools, CallerIdentity caller) {
        requireValidate(caller);
        var e = store.find(id).orElseThrow(() -> new McpEndpointNotFoundException(id));
        var known = new java.util.HashSet<String>();
        if (e.discovery() != null && e.discovery().get("tools") instanceof List<?> discovered) {
            for (var t : discovered) {
                if (t instanceof Map<?, ?> m && m.get("name") instanceof String n) {
                    known.add(n);
                }
            }
        }
        var chosen = (tools == null ? List.<String>of() : tools).stream().filter(known::contains).distinct().toList();
        var at = clock.instant();
        tx.executeWithoutResult(status -> {
            store.consultTools(id, chosen, at);
            audit.recordAllowed(caller, "MCP_CONSULT_TOOLS", OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null, Map.of("tools", chosen));
        });
        return store.find(id).orElseThrow();
    }

    /** What kind of endpoint this is, as registered; empty when there is none. No caller: nothing is read but the kind. */
    public java.util.Optional<McpEndpoint.Kind> kindOf(UUID id) {
        return id == null ? java.util.Optional.empty() : store.find(id).map(McpEndpoint::kind);
    }

    /** The MCPs and tools the conversation may consult right now: a chosen list, and a way in (a kept credential, or none needed). */
    public List<McpEndpoint> consultable() {
        return store.consultable().stream()
                .filter(e -> e.authMode() == McpEndpoint.AuthMode.NONE || e.hasCredential()
                        && (e.authMode() != McpEndpoint.AuthMode.CLIENT_CREDENTIALS || e.oauth() != null))
                .toList();
    }

    /**
     * The conversation consults a foreign MCP on the person's behalf: EdrakQi's
     * chat agent asks Labeeb what it holds. Only a tool the person chose, only
     * under the credential the person kept; the person is the audited caller.
     */
    /**
     * How long an endpoint is given to answer, by what it is.
     *
     * <p>Thirty seconds is right for a capability: it looks something up, and
     * one that has not answered in half a minute is not thinking, it is stuck.
     * A language model is a different animal. Measured on 25 September against
     * ISC's own enterprise endpoint, a schema-checked answer over the sixteen
     * facets completed at 29.2, 31.0 and 29.9 seconds, and its own contract
     * allows ninety — so thirty cut honest answers off mid-thought, and one
     * staging consult had already failed with "Did not observe any item or
     * terminal signal within 30000ms".
     *
     * <p>Raising it for everything would have been the easy mistake: a slow
     * foreign endpoint would then hold a person's turn, or the MCPs page, for
     * two minutes instead of thirty seconds. So the patience is spent where it
     * was earned — on the enterprise, which is the only endpoint that writes
     * language. A dead host still fails in ten seconds either way; this is only
     * about how long a live one may take to think.
     */
    private Duration patience(McpEndpoint endpoint) {
        return endpoint.kind() == McpEndpoint.Kind.LABEEB ? Duration.ofSeconds(120) : Duration.ofSeconds(30);
    }

    public CallResult consult(UUID id, String tool, Map<String, Object> input, CallerIdentity caller) {
        return consult(id, tool, input, caller, null);
    }

    /**
     * Consult an endpoint and take its answer as it is written.
     *
     * <p>EdrakQi already asked every endpoint to stream — a progress token has
     * gone out with every consult since 23 September — and then counted the
     * pieces and threw the words away. That was enough to say an endpoint
     * streams; it is not enough to let a person read an answer as it forms.
     * Now the pieces go to whoever asked for them, and a caller that wants
     * nothing is exactly as it was.
     *
     * @param asItIsWritten each new piece of text, in order, on the notification's
     *                      own thread; null to ignore them as before
     */
    public CallResult consult(UUID id, String tool, Map<String, Object> input, CallerIdentity caller,
                              java.util.function.Consumer<String> asItIsWritten) {
        var endpoint = store.find(id).orElseThrow(() -> new McpEndpointNotFoundException(id));
        if (policy.resting(id)) {
            // Asking a system that is down is not diligence. Ruling A1 from
            // Labeeb's team, 27 September, after EdrakQi sent 28 calls in a
            // minute into an outage that was already being fixed.
            return new CallResult(false, true, endpoint.name() + " is not answering; EdrakQi is leaving it alone for "
                    + policy.restSeconds(id) + " more second(s) rather than asking again.", null);
        }
        CallResult last = null;
        for (var attempt = 1; attempt <= ConsultPolicy.ATTEMPTS; attempt++) {
            var wait = policy.waitBefore(attempt);
            if (!wait.isZero()) {
                try {
                    Thread.sleep(wait.toMillis());
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    return last;
                }
            }
            last = attempt(id, tool, input, caller, asItIsWritten);
            if (Thread.currentThread().isInterrupted()) {
                // EdrakQi abandoned this call itself - a directive's fallback
                // fired, or the expert spoke again first - and the endpoint was
                // still thinking. That says nothing about the endpoint. Counted
                // as a failure, five abandoned directives in a row rested a
                // healthy LabeebLLM for a minute and every directive after them
                // fell back (measured on EdrakDev, 15 October 2026).
                return last;
            }
            if (last.ok() && !last.isError()) {
                policy.answered(id);
                return last;
            }
            if (!policy.meansLater(last.text())) {
                // The same request will fail the same way. Say so once — and
                // count it against the endpoint only if the endpoint is what
                // failed. A tool that answers "capability not found" has
                // answered; a run of honest refusals is not an outage.
                if (last.ok() || policy.aboutTheRequest(last.text())) {
                    policy.answered(id);
                } else {
                    policy.failed(id, endpoint.name());
                }
                return last;
            }
            if (attempt < ConsultPolicy.ATTEMPTS) {
                log.info("{} could not answer {} ({}); attempt {} of {}", endpoint.name(), tool,
                        last.text(), attempt + 1, ConsultPolicy.ATTEMPTS);
            }
        }
        policy.failed(id, endpoint.name());
        return last;
    }

    /** One call, made once. Every decision about asking again is taken above. */
    private CallResult attempt(UUID id, String tool, Map<String, Object> input, CallerIdentity caller,
                               java.util.function.Consumer<String> asItIsWritten) {
        var e = store.find(id).orElseThrow(() -> new McpEndpointNotFoundException(id));
        if (!e.consultTools().contains(tool)) {
            return new CallResult(false, true, "EdrakQi may not use " + tool + " on " + e.name() + ": nobody has allowed it.", null);
        }
        String bearer;
        if (e.authMode() == McpEndpoint.AuthMode.CLIENT_CREDENTIALS) {
            try {
                bearer = clientToken(e);
            } catch (RuntimeException noToken) {
                return new CallResult(false, true, e.name() + " could not be consulted: " + rootMessage(noToken), null);
            }
        } else {
            bearer = e.hasCredential() ? vault.open(e.credentialEnc()) : null;
        }
        if (e.authMode() != McpEndpoint.AuthMode.NONE && bearer == null) {
            return new CallResult(false, true, "No credential is kept for " + e.name() + "; keep one on the MCPs page.", null);
        }
        // A fetched token is renewed under a kept connection: the connection carries the token it was opened with,
        // so a new token is a new connection.
        var fingerprint = e.url() + e.endpointPath() + "|" + e.transport() + "|" + e.authMode()
                + "|" + (e.credentialSetAt() == null ? "" : e.credentialSetAt())
                + (e.authMode() == McpEndpoint.AuthMode.CLIENT_CREDENTIALS ? "|" + Integer.toHexString(bearer.hashCode()) : "");
        var connection = take(e, bearer, fingerprint);
        var keepIt = false;
        // Ask for the answer as it is written. A server that streams sends
        // notifications/progress as it generates; one that does not simply
        // ignores the token, so this costs nothing to ask for.
        var token = "edrakqi-" + UUID.randomUUID();
        var stream = new Streamed(System.nanoTime(), asItIsWritten);
        streaming.put(token, stream);
        try {
            var result = connection.client().callTool(McpSchema.CallToolRequest.builder()
                    .name(tool).arguments(input == null ? Map.of() : input)
                    .meta(Map.of("progressToken", token)).build());
            keepIt = true;
            var text = new StringBuilder();
            for (var c : result.content() == null ? List.<McpSchema.Content>of() : result.content()) {
                if (c instanceof McpSchema.TextContent tc) {
                    text.append(tc.text()).append('\n');
                }
            }
            var isError = Boolean.TRUE.equals(result.isError());
            tx.executeWithoutResult(status -> audit.recordAllowed(caller, "MCP_CONSULT", OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null,
                    Map.of("tool", tool, "isError", isError)));
            // The other half of the wire. The audit row above records that a
            // consult happened and whether it errored - the tool's name and a
            // boolean - which is why EdrakQi could not show what it had asked
            // Labeeb or what Labeeb said back, including every generate_text
            // call its own conversation is made of.
            onTheWire(tool, input, text.toString().strip(), e.name(), caller,
                    isError ? com.isc.edrak.wire.WireTap.Outcome.REFUSED
                            : com.isc.edrak.wire.WireTap.Outcome.ANSWERED,
                    null, stream.startedAtNanos);
            return new CallResult(true, isError, text.toString().strip(), result.structuredContent());
        } catch (RuntimeException failure) {
            var why = rootMessage(failure, e.url());
            if (e.authMode() == McpEndpoint.AuthMode.CLIENT_CREDENTIALS) {
                // The held token may be what was refused (revoked, or the server's clock): the next call fetches anew.
                oauthTokens.forget(e.id());
            }
            tx.executeWithoutResult(status -> audit.recordFailed(caller, "MCP_CONSULT", OBJECT_TYPE, e.id(), McpDirectoryService.auditRef(e.name()), null,
                    Map.of("tool", tool, "failure", why)));
            onTheWire(tool, input, null, e.name(), caller,
                    com.isc.edrak.wire.WireTap.Outcome.FAILED, why, stream.startedAtNanos);
            if (abandoned(failure)) {
                // The client swallowed the interrupt into its own exception.
                // Put it back - after the audit row, whose connection a set
                // flag would refuse - so the caller above knows it was us.
                Thread.currentThread().interrupt();
                return new CallResult(false, true, e.name() + " was not waited for: EdrakQi abandoned the call", null);
            }
            return new CallResult(false, true, e.name() + " could not be consulted: " + why, null);
        } finally {
            if (stream.chunks.get() > 0) {
                log.debug("MCP {}: {} answered in {} piece(s), the first after {} ms", e.name(), tool,
                        stream.chunks.get(), stream.firstChunkMs());
            }
            // Left a moment for a notification that crosses the result on the wire.
            streaming.remove(token);
            if (keepIt) {
                give(e.id(), connection);
            } else {
                close(connection);
            }
        }
    }

    /**
     * What arrived while one call was being answered.
     *
     * <p>A server that supports it writes the answer as it goes
     * (notifications/progress against the token the call carried), which is
     * how EdrakQi can tell a slow answer from a stalled one, and how it knows
     * — as a fact, not a claim — that an endpoint streams.
     */
    private static final class Streamed {
        private final long startedAtNanos;
        private final java.util.concurrent.atomic.AtomicInteger chunks = new java.util.concurrent.atomic.AtomicInteger();
        private volatile long firstChunkNanos;
        /** Where the words go as they are written, when the caller wants them. */
        private final java.util.function.Consumer<String> asItIsWritten;

        Streamed(long startedAtNanos, java.util.function.Consumer<String> asItIsWritten) {
            this.startedAtNanos = startedAtNanos;
            this.asItIsWritten = asItIsWritten;
        }

        void chunk(String written) {
            if (chunks.getAndIncrement() == 0) {
                firstChunkNanos = System.nanoTime();
            }
            if (asItIsWritten != null && written != null && !written.isEmpty()) {
                try {
                    asItIsWritten.accept(written);
                } catch (RuntimeException theCallerBroke) {
                    // A caller that cannot take the next piece must not stop the
                    // answer arriving: the whole of it is in the result anyway.
                    log.debug("A streamed piece could not be delivered: {}", theCallerBroke.getMessage());
                }
            }
        }

        long firstChunkMs() {
            return firstChunkNanos == 0 ? -1 : (firstChunkNanos - startedAtNanos) / 1_000_000;
        }
    }

    private final java.util.concurrent.ConcurrentHashMap<String, Streamed> streaming = new java.util.concurrent.ConcurrentHashMap<>();
    /** Endpoints seen to stream, so the fact is logged once rather than per call. */
    private final java.util.concurrent.ConcurrentHashMap<UUID, Boolean> streams = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * A few connections per endpoint, kept between consults.
     *
     * <p>Two failures, one after the other, taught this shape. Opening a
     * connection for every consult made the Arabic pass unusable: each call
     * paid an initialize, a prompts/list and a tools/list before a word was
     * generated. Keeping exactly one made it worse in a different way: the
     * browser asks for three batches at once, and they queued behind a single
     * lock, so a page took three times one call instead of one.
     *
     * <p>So: a small pool. A caller takes a connection, uses it alone (the
     * sync client is not re-entrant), and gives it back; a connection is
     * discarded when the endpoint changes, its credential changes, or a call
     * fails, so a kept connection never outlives what it was opened with.
     */
    private static final int KEPT_PER_ENDPOINT = 4;

    private record Pooled(McpSyncClient client, String fingerprint) {
    }

    private final java.util.concurrent.ConcurrentHashMap<UUID, java.util.concurrent.ConcurrentLinkedDeque<Pooled>> kept =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** A connection for this endpoint: one from the pool, or a new one. */
    private Pooled take(McpEndpoint e, String bearer, String fingerprint) {
        var pool = kept.computeIfAbsent(e.id(), any -> new java.util.concurrent.ConcurrentLinkedDeque<>());
        Pooled free;
        while ((free = pool.pollFirst()) != null) {
            if (free.fingerprint().equals(fingerprint)) {
                return free;
            }
            close(free); // the endpoint or its credential changed under it
        }
        log.info("MCP {}: opening a connection to keep", e.name());
        return new Pooled(connect(e, bearer), fingerprint);
    }

    /** Give it back, unless the pool is full or it is stale. */
    private void give(UUID id, Pooled connection) {
        var pool = kept.get(id);
        if (pool == null || pool.size() >= KEPT_PER_ENDPOINT) {
            close(connection);
            return;
        }
        pool.addFirst(connection);
    }

    /** Forget every kept connection for an endpoint: whenever it changes, and on a failure. */
    private void drop(UUID id) {
        var pool = kept.remove(id);
        if (pool != null) {
            Pooled gone;
            while ((gone = pool.pollFirst()) != null) {
                close(gone);
            }
        }
    }

    private static void close(Pooled connection) {
        try {
            connection.client().close();
        } catch (RuntimeException ignored) {
            // the connection is a courtesy
        }
    }

    /** Whether the capability behind this endpoint has identified itself in EdrakQi's register. */
    public Identification identification(McpEndpoint e) {
        var candidates = new ArrayList<String>();
        if (e.expectedRegistryId() != null) {
            candidates.add(e.expectedRegistryId());
        }
        if (e.discovery() != null && e.discovery().get("server") instanceof Map<?, ?> server
                && server.get("name") instanceof String name && !name.isBlank()) {
            candidates.add(name);
        }
        for (var c : candidates) {
            var found = capabilities.findByRegistryId(c);
            if (found.isPresent()) {
                return new Identification(true, found.get().getRegistryId(), found.get().getPublicId(), found.get().getName());
            }
        }
        return new Identification(false, candidates.isEmpty() ? null : candidates.get(0), null, null);
    }

    // ── connecting ────────────────────────────────────────────────────────

    /**
     * Enough of a token to recognise it, never enough to use it: the first
     * characters, the last four and its length. A refusal that says only
     * "authorization error" leaves a person guessing whether the token they
     * pasted is the token that arrived — and a paste that lost its tail, or a
     * field that autofilled something else, looks exactly like a wrong key.
     */
    static String fingerprint(String bearer) {
        if (bearer == null || bearer.isBlank()) {
            return "no token";
        }
        var t = bearer.strip();
        if (t.length() <= 12) {
            return "a token of " + t.length() + " characters";
        }
        return t.substring(0, 6) + "…" + t.substring(t.length() - 4) + " (" + t.length() + " characters)";
    }

    private McpSyncClient connect(McpEndpoint e, String bearer) {
        if (e.authMode() == McpEndpoint.AuthMode.BEARER && (bearer == null || bearer.isBlank())) {
            throw new IllegalArgumentException("This MCP expects a bearer token; supply one for the test.");
        }
        if (e.authMode() == McpEndpoint.AuthMode.CLIENT_CREDENTIALS && (bearer == null || bearer.isBlank())) {
            throw new IllegalArgumentException("This MCP signs in as an OAuth client and no token was fetched.");
        }
        var request = HttpRequest.newBuilder();
        // Calls were arriving at the enterprise as "Java-http-client/21", which
        // tells nobody whose service is calling (A7, 27 September).
        request.header("User-Agent", USER_AGENT);
        var token = Bearer.clean(bearer).token();
        if (!token.isEmpty()) {
            request.header("Authorization", "Bearer " + token);
        }
        var transport = switch (e.transport()) {
            case STREAMABLE_HTTP -> HttpClientStreamableHttpTransport.builder(e.url())
                    .endpoint(e.endpointPath()).connectTimeout(Duration.ofSeconds(10)).requestBuilder(request)
                    .clientBuilder(HttpWitness.builder()).build();
            case SSE -> HttpClientSseClientTransport.builder(e.url())
                    .sseEndpoint(e.endpointPath()).connectTimeout(Duration.ofSeconds(10)).requestBuilder(request)
                    .clientBuilder(HttpWitness.builder()).build();
        };
        var client = McpClient.sync(transport)
                .progressConsumer(notification -> {
                    // Said once per endpoint, from the consumer itself: a notification can
                    // arrive a moment after the result, and a fact must not depend on that race.
                    if (streams.putIfAbsent(e.id(), Boolean.TRUE) == null) {
                        log.info("MCP {} streams: its answers arrive as they are written", e.name());
                    }
                    var watching = streaming.get(String.valueOf(notification.progressToken()));
                    if (watching != null) {
                        watching.chunk(notification.message());
                    }
                })
                .clientInfo(new McpSchema.Implementation("edrakqi", CLIENT_VERSION))
                .requestTimeout(patience(e))
                .initializationTimeout(Duration.ofSeconds(20))
                .build();
        client.initialize();
        return client;
    }

    private static List<Map<String, Object>> listResources(McpSyncClient client) {
        try {
            var out = new ArrayList<Map<String, Object>>();
            for (var r : client.listResources().resources()) {
                out.add(Map.of("uri", nz(r.uri()), "name", nz(r.name()), "title", nz(r.title())));
            }
            return out;
        } catch (RuntimeException notOffered) {
            return List.of();
        }
    }

    private static List<Map<String, Object>> listPrompts(McpSyncClient client) {
        try {
            var out = new ArrayList<Map<String, Object>>();
            for (var p : client.listPrompts().prompts()) {
                out.add(Map.of("name", nz(p.name()), "title", nz(p.title())));
            }
            return out;
        } catch (RuntimeException notOffered) {
            return List.of();
        }
    }

    // ── rules ─────────────────────────────────────────────────────────────

    /** http(s) only, and never this process's own loopback: a person's token must not be turned on EdrakQi itself. */
    static String normalise(String raw, boolean allowLoopback) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("The MCP's URL is required.");
        }
        URI uri;
        try {
            uri = URI.create(raw.strip());
        } catch (IllegalArgumentException bad) {
            throw new IllegalArgumentException("Not a URL: " + raw);
        }
        var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("The MCP's URL must be http or https.");
        }
        var host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
        if (host.isBlank()) {
            throw new IllegalArgumentException("The MCP's URL needs a host.");
        }
        if (!allowLoopback && (host.equals("localhost") || host.startsWith("127.") || host.equals("::1") || host.equals("[::1]"))) {
            throw new IllegalArgumentException("A loopback address is refused: register the MCP by the name its own clients use.");
        }
        // The address is the origin, and nothing else. A path typed into it —
        // https://host/serve with /mcp/edrakqi beside it — is not harmless: the
        // transport resolves an absolute endpoint against the base, so "/serve"
        // is dropped and the request lands on a different server at the same
        // host. That refusal is indistinguishable from a bad key, and was.
        return scheme + "://" + host + (uri.getPort() > 0 ? ":" + uri.getPort() : "");
    }

    /** Whatever path was typed into the address, in front of the endpoint's own. */
    static String pathIn(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        try {
            var path = URI.create(raw.strip()).getPath();
            if (path == null || path.isBlank() || path.equals("/")) {
                return "";
            }
            var p = path.startsWith("/") ? path : "/" + path;
            return p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
        } catch (IllegalArgumentException notAUrl) {
            return "";
        }
    }

    /**
     * The whole path a request goes to, however the person split it between the
     * address and the endpoint.
     */
    static String wholePath(String rawUrl, McpEndpoint.Transport transport, String given) {
        var inUrl = pathIn(rawUrl);
        if (given == null || given.isBlank()) {
            return inUrl.isEmpty() ? path(transport, null) : inUrl;
        }
        var rest = given.strip();
        if (!rest.startsWith("/")) {
            rest = "/" + rest;
        }
        if (rest.endsWith("/")) {
            rest = rest.substring(0, rest.length() - 1);
        }
        return inUrl.isEmpty() || rest.startsWith(inUrl) ? rest : inUrl + rest;
    }

    static String path(McpEndpoint.Transport transport, String given) {
        if (given != null && !given.isBlank()) {
            return given.startsWith("/") ? given.strip() : "/" + given.strip();
        }
        return transport == McpEndpoint.Transport.SSE ? "/sse" : "/mcp";
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /**
     * Records one outbound consult on the wire, and never lets doing so affect
     * the consult. See {@link com.isc.edrak.wire.WireTap} for why the capture
     * is always subordinate to the thing captured.
     */
    private void onTheWire(String tool, Map<String, Object> input, String answer, String endpointName,
                           com.isc.edrak.security.CallerIdentity caller,
                           com.isc.edrak.wire.WireTap.Outcome outcome, String errorText, long beganNanos) {
        try {
            var tap = wire.getIfAvailable();
            if (tap == null || !tap.enabled()) {
                return;
            }
            tap.record(com.isc.edrak.wire.WireTap.Direction.OUTBOUND, tool, caller,
                    com.isc.edrak.session.OriginSession.current(), null, endpointName, input, answer,
                    outcome, errorText, (System.nanoTime() - beganNanos) / 1_000_000L);
        } catch (RuntimeException notRecorded) {
            // WireTap swallows its own failures; this is for the provider.
            log.warn("The wire was not recorded for {} on {}: {}", tool, endpointName, notRecorded.getMessage());
        }
    }

    /** What a discovery is recorded under on the wire: the MCP methods it sends, in order. */
    static final String DISCOVER = "initialize+tools/list+resources/list+prompts/list";

    /** What a discovery asked, as the wire keeps it: where and how, never with what credential. */
    private static Map<String, Object> discoveryAsked(McpEndpoint e) {
        var asked = new LinkedHashMap<String, Object>();
        asked.put("url", e.url());
        asked.put("endpointPath", nz(e.endpointPath()));
        asked.put("transport", e.transport().name());
        asked.put("authMode", e.authMode().name());
        return asked;
    }

    private static final tools.jackson.databind.ObjectMapper WIRE_JSON = new tools.jackson.databind.ObjectMapper();

    private static String asText(Map<String, Object> snapshot) {
        try {
            return WIRE_JSON.writeValueAsString(snapshot);
        } catch (RuntimeException unserialisable) {
            return String.valueOf(snapshot);
        }
    }

    /**
     * Whether a call failed because the thread making it was interrupted:
     * EdrakQi stopped waiting, the endpoint did not fail. A socket timeout is
     * an InterruptedIOException too, and is the endpoint's, so it is not one.
     */
    static boolean abandoned(Throwable t) {
        for (var c = t; c != null; c = c.getCause() == c ? null : c.getCause()) {
            if (c instanceof InterruptedException || c instanceof java.nio.channels.ClosedByInterruptException
                    || c instanceof java.util.concurrent.CancellationException) {
                return true;
            }
            if (c instanceof java.io.InterruptedIOException && !(c instanceof java.net.SocketTimeoutException)) {
                return true;
            }
        }
        return false;
    }

    private static String rootMessage(Throwable t) {
        return rootMessage(t, null);
    }

    /**
     * What went wrong, in words a person can act on. A failure to reach the address says so and names its host: the
     * bare exception ("UnresolvedAddressException") told nobody that the server's name had no DNS record
     * (22 November 2026, Gini at qi-omni-gateway.qi.iq).
     */
    static String rootMessage(Throwable t, String url) {
        var c = t;
        var unresolved = false;
        var refused = false;
        var timedOut = false;
        for (var x = t; x != null; x = x.getCause() == x ? null : x.getCause()) {
            unresolved |= x instanceof java.nio.channels.UnresolvedAddressException || x instanceof java.net.UnknownHostException;
            refused |= x instanceof java.net.ConnectException && x.getMessage() != null
                    && x.getMessage().toLowerCase().contains("refused");
            timedOut |= x instanceof java.net.http.HttpConnectTimeoutException
                    || (x instanceof java.net.ConnectException && x.getMessage() != null
                        && x.getMessage().toLowerCase().contains("timed out"));
            c = x;
        }
        var host = hostOf(url);
        for (var x = t; x != null; x = x.getCause() == x ? null : x.getCause()) {
            var heard = x instanceof io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException a
                    ? HttpWitness.heard(a.getResponseInfo()) : HttpWitness.heard(x.getMessage());
            if (heard.isPresent()) {
                return host + " answered " + heard.get().say() + ". " + advice(heard.get().status());
            }
        }
        if (unresolved) {
            return "The address " + host + " could not be found: no DNS record answers for it from this server. If it "
                    + "is reachable only inside its own network or VPN, ask its team for an address this server can "
                    + "reach, or for its exact name.";
        }
        if (refused) {
            return host + " refused the connection: nothing listens there on that port, or a firewall turns this "
                    + "server away. Check the address and port with its team.";
        }
        if (timedOut) {
            return host + " did not answer in time: a firewall may be dropping this server's requests. Ask its team to "
                    + "allow this server, or check the address.";
        }
        var m = c.getMessage();
        return m == null || m.isBlank() ? c.getClass().getSimpleName() : m;
    }

    /** What a status says to do, in a sentence (23 November 2026, Gini's calls failing with no status named). */
    static String advice(int status) {
        return switch (status) {
            case 401 -> "It did not accept EdrakQi's credentials: check the token, or the client id and secret.";
            case 403 -> "It knows EdrakQi but does not allow this: ask its team to grant this client the tool.";
            case 404 -> "It has nothing at this address: check the path with its team.";
            case 408, 504 -> "It gave up waiting for the service behind it: ask its team whether that service is up "
                    + "and reachable from the gateway.";
            case 429 -> "It is limiting EdrakQi's calls: wait, or ask its team for a higher allowance.";
            case 502, 503 -> "The service behind it is down or unreachable: ask its team.";
            default -> status >= 500 ? "It failed on its side: ask its team, giving the time of the call."
                    : "It refused the call: ask its team what this status means for this tool.";
        };
    }

    private static String hostOf(String url) {
        if (url == null) {
            return "the server";
        }
        try {
            var host = java.net.URI.create(url.strip()).getHost();
            return host == null || host.isBlank() ? url.strip() : host;
        } catch (IllegalArgumentException bad) {
            return url.strip();
        }
    }

    private static void requireRead(CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Caller lacks the " + CallerIdentity.SCOPE_READ + " scope.");
        }
    }

    private static void requireValidate(CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("Registering and testing MCPs is a person's act under the "
                    + CallerIdentity.SCOPE_VALIDATE + " scope.");
        }
    }

    /**
     * The HTTP status and the first words of an MCP server's reply when it answers a call with an error (owner, 23
     * November 2026: "record the HTTP status").
     *
     * <p>Gini, 23 November 2026: every {@code tools/call} failed after 5.2 seconds as
     * {@code Failed to send message: DummyEvent[responseInfo=jdk.internal.net.http.ResponseInfoImpl@5cbdf47]}. The MCP
     * library raises that for any status other than 2xx, 400 and 404 and keeps the status to itself, so nobody could say
     * whether the gateway refused (401, 403), failed (500) or gave up on the service behind it (502, 504).
     *
     * <p>The library takes an {@link HttpClient.Builder}; the client it builds here hands every response to the
     * library's own body handler as before, and notes each non-2xx one: its status and up to {@link #SNIPPET} bytes of
     * its body, under the identity of the response's {@link HttpResponse.ResponseInfo}. The library's error names that
     * same object ({@code ResponseInfoImpl@<hex>}), so {@link #heard(String)} finds what was noted for it. Kept for the
     * last {@link #KEPT} such replies only; nothing of a 2xx reply, and no request, is kept.
     */
    static final class HttpWitness {

        static final int SNIPPET = 300;
        static final int KEPT = 256;
        private static final Pattern NAMED = Pattern.compile("ResponseInfoImpl@([0-9a-f]+)");

        /** What a non-2xx reply said. */
        record Heard(int status, String body) {
            /** "HTTP 504: <body>", the body's whitespace folded; "HTTP 504" when it had none. */
            String say() {
                var words = body == null ? "" : body.replaceAll("\\s+", " ").strip();
                return "HTTP " + status + (words.isEmpty() ? "" : ": " + words);
            }
        }

        private static final Map<Integer, Heard> HEARD = java.util.Collections.synchronizedMap(
                new LinkedHashMap<>(64, 0.75f, false) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<Integer, Heard> eldest) {
                        return size() > KEPT;
                    }
                });

        private HttpWitness() {
        }

        /** What was noted for the response a library error names; empty when it names none or nothing was noted. */
        static Optional<Heard> heard(String message) {
            if (message == null) {
                return Optional.empty();
            }
            var m = NAMED.matcher(message);
            if (!m.find()) {
                return Optional.empty();
            }
            try {
                return Optional.ofNullable(HEARD.get(Integer.parseUnsignedInt(m.group(1), 16)));
            } catch (NumberFormatException notAHash) {
                return Optional.empty();
            }
        }

        /**
         * What was noted for a response the library hands over itself, as its 401/403 refusal does
         * ({@code McpHttpClientTransportAuthorizationException}, "Authorization error when sending message"); its bare
         * status when nothing was noted.
         */
        static Optional<Heard> heard(HttpResponse.ResponseInfo info) {
            if (info == null) {
                return Optional.empty();
            }
            var noted = HEARD.get(System.identityHashCode(info));
            return Optional.of(noted != null && noted.status() == info.statusCode() ? noted : new Heard(info.statusCode(), ""));
        }

        /** The library's default builder, building a client that notes non-2xx replies. */
        static HttpClient.Builder builder() {
            return new Witnessing(HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1));
        }

        static <T> HttpResponse.BodyHandler<T> noting(HttpResponse.BodyHandler<T> handler) {
            return info -> {
                var inner = handler.apply(info);
                if (info.statusCode() >= 200 && info.statusCode() < 300) {
                    return inner;
                }
                var key = System.identityHashCode(info);
                HEARD.put(key, new Heard(info.statusCode(), ""));
                return new Teeing<>(inner, key, info.statusCode());
            };
        }

        /** Passes the body on untouched, keeping its first {@link #SNIPPET} bytes. */
        private static final class Teeing<T> implements HttpResponse.BodySubscriber<T> {
            private final HttpResponse.BodySubscriber<T> inner;
            private final int key;
            private final int status;
            private final byte[] kept = new byte[SNIPPET];
            private int size;

            Teeing(HttpResponse.BodySubscriber<T> inner, int key, int status) {
                this.inner = inner;
                this.key = key;
                this.status = status;
            }

            @Override
            public CompletionStage<T> getBody() {
                return inner.getBody();
            }

            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                inner.onSubscribe(subscription);
            }

            @Override
            public void onNext(List<ByteBuffer> items) {
                synchronized (kept) {
                    for (var b : items) {
                        var d = b.duplicate();
                        var n = Math.min(d.remaining(), SNIPPET - size);
                        if (n > 0) {
                            d.get(kept, size, n);
                            size += n;
                        }
                    }
                    HEARD.put(key, new Heard(status, new String(kept, 0, size, StandardCharsets.UTF_8)));
                }
                inner.onNext(items);
            }

            @Override
            public void onError(Throwable throwable) {
                inner.onError(throwable);
            }

            @Override
            public void onComplete() {
                inner.onComplete();
            }
        }

        private static final class Witnessing implements HttpClient.Builder {
            private final HttpClient.Builder base;

            Witnessing(HttpClient.Builder base) {
                this.base = base;
            }

            @Override public HttpClient.Builder cookieHandler(CookieHandler h) { base.cookieHandler(h); return this; }
            @Override public HttpClient.Builder connectTimeout(Duration d) { base.connectTimeout(d); return this; }
            @Override public HttpClient.Builder sslContext(SSLContext c) { base.sslContext(c); return this; }
            @Override public HttpClient.Builder sslParameters(SSLParameters p) { base.sslParameters(p); return this; }
            @Override public HttpClient.Builder executor(Executor e) { base.executor(e); return this; }
            @Override public HttpClient.Builder followRedirects(HttpClient.Redirect r) { base.followRedirects(r); return this; }
            @Override public HttpClient.Builder version(HttpClient.Version v) { base.version(v); return this; }
            @Override public HttpClient.Builder priority(int p) { base.priority(p); return this; }
            @Override public HttpClient.Builder proxy(ProxySelector s) { base.proxy(s); return this; }
            @Override public HttpClient.Builder authenticator(Authenticator a) { base.authenticator(a); return this; }
            @Override public HttpClient.Builder localAddress(InetAddress a) { base.localAddress(a); return this; }

            @Override
            public HttpClient build() {
                return new Witnessed(base.build());
            }
        }

        /** The built client, every call made by it; responses pass through {@link #noting}. */
        private static final class Witnessed extends HttpClient {
            private final HttpClient c;

            Witnessed(HttpClient c) {
                this.c = c;
            }

            @Override public Optional<CookieHandler> cookieHandler() { return c.cookieHandler(); }
            @Override public Optional<Duration> connectTimeout() { return c.connectTimeout(); }
            @Override public Redirect followRedirects() { return c.followRedirects(); }
            @Override public Optional<ProxySelector> proxy() { return c.proxy(); }
            @Override public SSLContext sslContext() { return c.sslContext(); }
            @Override public SSLParameters sslParameters() { return c.sslParameters(); }
            @Override public Optional<Authenticator> authenticator() { return c.authenticator(); }
            @Override public Version version() { return c.version(); }
            @Override public Optional<Executor> executor() { return c.executor(); }

            @Override
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
                    throws IOException, InterruptedException {
                return c.send(request, noting(handler));
            }

            @Override
            public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
                return c.sendAsync(request, noting(handler));
            }

            @Override
            public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest request, HttpResponse.BodyHandler<T> handler,
                                                                    HttpResponse.PushPromiseHandler<T> push) {
                return c.sendAsync(request, noting(handler), push);
            }

            @Override public void shutdown() { c.shutdown(); }
            @Override public void shutdownNow() { c.shutdownNow(); }
            @Override public boolean awaitTermination(Duration d) throws InterruptedException { return c.awaitTermination(d); }
            @Override public boolean isTerminated() { return c.isTerminated(); }
            @Override public void close() { c.close(); }
        }
    }
}
