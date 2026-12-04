package com.isc.edrak.api;

import com.isc.edrak.access.AgentKey;
import com.isc.edrak.access.AgentKeyService;
import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

/**
 * Agent access keys, for the console's "Agent access" panel.
 *
 * <p>Under {@code /api/v1/admin} so every POST needs the validate scope before
 * the service applies its own, stricter rule (a human, never an agent). The
 * token is in the response exactly once; the list never carries it.
 */
@RestController
@RequestMapping("/api/v1/admin/agent-keys")
public class AgentKeyController {

    private final AgentKeyService service;
    private final CallerIdentityResolver callerResolver;
    private final Clock clock;

    public AgentKeyController(AgentKeyService service, CallerIdentityResolver callerResolver, Clock clock) {
        this.service = service;
        this.callerResolver = callerResolver;
        this.clock = clock;
    }

    @GetMapping
    public List<KeyResponse> all() {
        var now = clock.instant();
        return service.all().stream().map(key -> KeyResponse.from(key, now)).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public IssuedResponse issue(@Valid @RequestBody IssueRequest request) {
        var issued = service.issue(new AgentKeyService.IssueCommand(
                request.agentId(), request.function(), request.clearance(), request.scopes(),
                request.ttlHours() == null ? null : Duration.ofHours(request.ttlHours()),
                request.purpose(),
                new com.isc.edrak.security.IssuedAgentClaims(request.agentClass(), request.actingForType(),
                        request.actingFor(), request.tenant())), callerResolver.current());
        return new IssuedResponse(KeyResponse.from(issued.key(), clock.instant()), issued.token());
    }

    @PostMapping("/{publicId}/revoke")
    public KeyResponse revoke(@PathVariable String publicId, @RequestBody(required = false) RevokeRequest request) {
        var key = service.revoke(publicId, request == null ? null : request.reason(), callerResolver.current());
        return KeyResponse.from(key, clock.instant());
    }

    public record IssueRequest(@NotBlank String agentId, @NotBlank String function,
                               Classification clearance, List<String> scopes, Long ttlHours,
                               @NotBlank String purpose,
                               String agentClass, String actingForType, String actingFor, String tenant) {
    }

    public record RevokeRequest(String reason) {
    }

    /** The record, never the token. */
    public record KeyResponse(String canonicalPublicId, String agentId, String subject, String function,
                              String clearance, List<String> scopes, String purpose, String issuedBy,
                              String issuedAt, String expiresAt, boolean live, String revokedBy,
                              String revokedAt, String revocationReason) {

        static KeyResponse from(AgentKey key, java.time.Instant now) {
            return new KeyResponse(key.getPublicId(), key.getAgentId(), key.getSubject(),
                    key.getFunctionCode(), key.getClearance().name(), key.getScopes(), key.getPurpose(),
                    key.getIssuedBy(), key.getIssuedAt().toString(), key.getExpiresAt().toString(),
                    key.isLive(now), key.getRevokedBy(),
                    key.getRevokedAt() == null ? null : key.getRevokedAt().toString(),
                    key.getRevocationReason());
        }
    }

    /** The token, once. */
    public record IssuedResponse(KeyResponse key, String token) {
    }
}
