package com.isc.edrak.ecosystem;

import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The directory of MCPs: register, test, discover, try a tool.
 *
 * <p>Served at {@code /api/v1/mcps}; the console's route is kept as an alias on
 * the same handler, under the same rules.
 */
@RestController
@RequestMapping({"/api/v1/mcps", "/api/v1/console/mcps"})
public class McpDirectoryController {

    private final McpDirectoryService directory;
    private final CallerIdentityResolver callerResolver;
    private final CapabilityServerService capabilityServers;

    public McpDirectoryController(McpDirectoryService directory, CallerIdentityResolver callerResolver,
                                  CapabilityServerService capabilityServers) {
        this.directory = directory;
        this.callerResolver = callerResolver;
        this.capabilityServers = capabilityServers;
    }

    /** A capability server's tools to file as Qi capabilities, the ones to confirm ticked (ADR-105). */
    public record FileCapabilitiesRequest(String ownerFunction, List<String> confirm) {
    }

    /** What a capability server's tools are in Qi's capability register. */
    @GetMapping("/{id}/capabilities")
    public CapabilityServerService.Filing capabilities(@PathVariable UUID id) {
        return capabilityServers.filing(id, callerResolver.current());
    }

    /** Files its tools as Qi capabilities, PROPOSED; the ticked ones are confirmed where this person may. */
    @PostMapping("/{id}/capabilities")
    public CapabilityServerService.Filing fileCapabilities(@PathVariable UUID id,
                                                           @RequestBody FileCapabilitiesRequest request) {
        return capabilityServers.file(id, request.ownerFunction(), request.confirm(), callerResolver.current());
    }

    public record EndpointRequest(@NotBlank String name, @NotNull McpEndpoint.Kind kind, @NotBlank String url,
                                  @NotNull McpEndpoint.Transport transport, String endpointPath,
                                  McpEndpoint.AuthMode authMode, String expectedRegistryId, String notes,
                                  OAuthRequest oauth) {
        McpDirectoryService.Registration toRegistration() {
            return new McpDirectoryService.Registration(name, kind, url, transport, endpointPath, authMode, expectedRegistryId, notes);
        }
    }

    /** The bearer travels with the test and is not kept. */
    public record TestRequest(String bearer) {
    }

    public record CallRequest(@NotBlank String tool, Map<String, Object> input, String bearer) {
    }

    public record EndpointResponse(UUID id, String name, McpEndpoint.Kind kind, String url, McpEndpoint.Transport transport,
                                   String endpointPath, McpEndpoint.AuthMode authMode, String expectedRegistryId, String notes,
                                   String createdBy, String createdAt, String addressChangedAt, String lastTestedAt, Boolean lastTestOk,
                                   String lastTestMessage, Map<String, Object> discovery,
                                   McpDirectoryService.Identification identification,
                                   boolean credentialKept, String credentialSetAt, List<String> consultTools,
                                   OAuthView oauth) {
        static EndpointResponse from(McpEndpoint e, McpDirectoryService.Identification id) {
            return new EndpointResponse(e.id(), e.name(), e.kind(), e.url(), e.transport(), e.endpointPath(), e.authMode(),
                    e.expectedRegistryId(), e.notes(), e.createdBy(), e.createdAt().toString(),
                    e.addressChangedAt() == null ? null : e.addressChangedAt().toString(),
                    e.lastTestedAt() == null ? null : e.lastTestedAt().toString(), e.lastTestOk(), e.lastTestMessage(),
                    e.discovery(), id, e.hasCredential(), e.credentialSetAt() == null ? null : e.credentialSetAt().toString(),
                    e.consultTools(), e.oauth() == null ? null : new OAuthView(e.oauth().tokenUrl(), e.oauth().clientId(),
                            e.oauth().scope(), e.oauth().audience(), e.hasCredential(), e.oauth().sharedClient(),
                            e.oauth().sharedName()));
        }
    }

    /**
     * The OAuth client EdrakQi signs in as (client credentials); the secret goes in and never comes back. With
     * {@code sharedClient}, a client saved once for several MCPs: only scope and audience are read, to ask for in
     * place of the client's.
     */
    public record OAuthRequest(String tokenUrl, String clientId, String clientSecret, String scope, String audience,
                               UUID sharedClient) {
        McpDirectoryService.OAuthClient toClient() {
            return new McpDirectoryService.OAuthClient(tokenUrl, clientId, clientSecret, scope, audience, sharedClient);
        }
    }

    /**
     * The OAuth client as the directory shows it: whether a secret is kept, never the secret; the shared client it is,
     * if it is one.
     */
    public record OAuthView(String tokenUrl, String clientId, String scope, String audience, boolean secretKept,
                            UUID sharedClient, String sharedName) {
    }

    /** The OAuth clients saved once for several MCPs; secrets never shown. */
    @GetMapping("/oauth-clients")
    public List<McpDirectoryService.SharedClientView> sharedClients() {
        return directory.sharedClients(callerResolver.current());
    }

    @GetMapping("/oauth-clients/{clientId}")
    public McpDirectoryService.SharedClientView sharedClient(@PathVariable UUID clientId) {
        return directory.sharedClient(clientId, callerResolver.current());
    }

    /** Saves an OAuth client once, to sign in to several MCPs with the same credentials. */
    @PostMapping("/oauth-clients")
    @ResponseStatus(HttpStatus.CREATED)
    public McpDirectoryService.SharedClientView saveSharedClient(
            @RequestBody McpDirectoryService.SharedClientRequest request) {
        return directory.saveSharedClient(null, request, callerResolver.current());
    }

    /** Changes a shared client; a blank secret keeps the one kept. Every MCP using it signs in with the change. */
    @PutMapping("/oauth-clients/{clientId}")
    public McpDirectoryService.SharedClientView changeSharedClient(@PathVariable UUID clientId,
            @RequestBody McpDirectoryService.SharedClientRequest request) {
        return directory.saveSharedClient(clientId, request, callerResolver.current());
    }

    /** Deletes a shared client no MCP uses any more. */
    @DeleteMapping("/oauth-clients/{clientId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSharedClient(@PathVariable UUID clientId) {
        directory.deleteSharedClient(clientId, callerResolver.current());
    }

    /** Sets the OAuth client EdrakQi signs in to this MCP as; it fetches its own tokens from then on. */
    @PutMapping("/{id}/oauth")
    public EndpointResponse oauth(@PathVariable UUID id, @RequestBody OAuthRequest request) {
        var e = directory.oauthClient(id, request.toClient(), callerResolver.current());
        return EndpointResponse.from(e, directory.identification(e));
    }

    public record CredentialRequest(String bearer) {
    }

    public record ConsultRequest(List<String> tools) {
    }

    /** Whether this instance can keep credentials at all (the environment's key is set). */
    @GetMapping("/vault")
    public Map<String, Object> vault() {
        callerResolver.current();
        return Map.of("available", directory.vaultAvailable());
    }

    @PostMapping("/{id}/credential")
    public EndpointResponse keepCredential(@PathVariable UUID id, @RequestBody CredentialRequest request) {
        var e = directory.keepCredential(id, request.bearer(), callerResolver.current());
        return EndpointResponse.from(e, directory.identification(e));
    }

    @DeleteMapping("/{id}/credential")
    public EndpointResponse forgetCredential(@PathVariable UUID id) {
        var e = directory.forgetCredential(id, callerResolver.current());
        return EndpointResponse.from(e, directory.identification(e));
    }

    @PutMapping("/{id}/consult")
    public EndpointResponse consult(@PathVariable UUID id, @RequestBody ConsultRequest request) {
        var e = directory.consultTools(id, request.tools(), callerResolver.current());
        return EndpointResponse.from(e, directory.identification(e));
    }

    @GetMapping
    public List<EndpointResponse> all() {
        var caller = callerResolver.current();
        return directory.all(caller).stream().map(e -> EndpointResponse.from(e, directory.identification(e))).toList();
    }

    @GetMapping("/{id}")
    public EndpointResponse get(@PathVariable UUID id) {
        var e = directory.require(id, callerResolver.current());
        return EndpointResponse.from(e, directory.identification(e));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public EndpointResponse register(@Valid @RequestBody EndpointRequest request) {
        var caller = callerResolver.current();
        if (request.authMode() == McpEndpoint.AuthMode.CLIENT_CREDENTIALS && request.oauth() != null) {
            // Checked before anything is registered, so a bad token URL leaves nothing half made.
            directory.checkOAuthClient(request.oauth().toClient());
        }
        var e = directory.register(request.toRegistration(), caller);
        if (request.authMode() == McpEndpoint.AuthMode.CLIENT_CREDENTIALS && request.oauth() != null) {
            e = directory.oauthClient(e.id(), request.oauth().toClient(), caller);
        }
        return EndpointResponse.from(e, directory.identification(e));
    }

    @PutMapping("/{id}")
    public EndpointResponse update(@PathVariable UUID id, @Valid @RequestBody EndpointRequest request) {
        var e = directory.update(id, request.toRegistration(), callerResolver.current());
        return EndpointResponse.from(e, directory.identification(e));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        directory.delete(id, callerResolver.current());
    }

    @PostMapping("/{id}/discover")
    public EndpointResponse discover(@PathVariable UUID id, @RequestBody(required = false) TestRequest request) {
        var e = directory.discover(id, request == null ? null : request.bearer(), callerResolver.current());
        return EndpointResponse.from(e, directory.identification(e));
    }

    @PostMapping("/{id}/call")
    public McpDirectoryService.CallResult call(@PathVariable UUID id, @Valid @RequestBody CallRequest request) {
        return directory.call(id, request.tool(), request.input(), request.bearer(), callerResolver.current());
    }
}
