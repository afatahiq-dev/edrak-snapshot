package com.isc.edrak.access;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.EdrakSecurityProperties;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Issues and revokes agent access keys — the bearer token a Claude agent or a
 * Hub component presents to EdrakQi's MCP endpoint.
 *
 * <p>Three rules, none configurable. A key is issued by a human holding the
 * validate scope: deciding who may act as an agent is an act of authority,
 * and an agent minting agent keys would be an agent granting itself
 * successors. A key carries the read and propose scopes and never validate,
 * because an agent may propose and may not confirm (section 2), and the key
 * cannot grant what its holder's kind forbids. A key lives at most thirty
 * days; the console default is one.
 *
 * <p>Keys are signed with the environment's own issuer, which today is the
 * local symmetric decoder. Where the enterprise identity provider is the
 * issuer — every deployed environment — this service refuses, and says so:
 * EdrakQi does not become a second identity provider by accident.
 */
@Service
public class AgentKeyService {

    static final String ISSUER = "edrak-local";
    static final String ACTION_ISSUE = "AGENT_KEY_ISSUED";
    static final String ACTION_REVOKE = "AGENT_KEY_REVOKED";
    static final String OBJECT_AGENT_KEY = "AGENT_KEY";
    static final Duration DEFAULT_TTL = Duration.ofDays(1);
    static final Duration MAX_TTL = Duration.ofDays(30);
    private static final Set<String> GRANTABLE = Set.of(CallerIdentity.SCOPE_READ, CallerIdentity.SCOPE_PROPOSE);

    private final AgentKeyRepository repository;
    private final EdrakSecurityProperties securityProperties;
    private final AuditService auditService;
    private final Clock clock;

    public AgentKeyService(AgentKeyRepository repository, EdrakSecurityProperties securityProperties,
                           AuditService auditService, Clock clock) {
        this.repository = repository;
        this.securityProperties = securityProperties;
        this.auditService = auditService;
        this.clock = clock;
    }

    /**
     * @param agentId    the agent's own identity, e.g. {@code claude-code-someone}
     * @param function   the business function the agent acts for
     * @param clearance  the most sensitive classification the agent may read
     * @param scopes     read and/or propose; validate is refused
     * @param ttl        how long the key lives; null for one day, never more than thirty
     * @param purpose    why this key exists, for the person who reviews the list
     */
    public record IssueCommand(String agentId, String function, Classification clearance,
                               List<String> scopes, Duration ttl, String purpose,
                               com.isc.edrak.security.IssuedAgentClaims relationship) {
        public IssueCommand(String agentId, String function, Classification clearance,
                            List<String> scopes, Duration ttl, String purpose) {
            this(agentId, function, clearance, scopes, ttl, purpose, com.isc.edrak.security.IssuedAgentClaims.NONE);
        }
    }

    /** The token, returned exactly once, beside its record. */
    public record IssuedKey(AgentKey key, String token) {
    }

    @Transactional
    public IssuedKey issue(IssueCommand command, CallerIdentity caller) {
        requireIssuingAuthority(caller);
        var localJwt = securityProperties.localJwt();
        if (!localJwt.enabled()) {
            throw new IllegalStateException(
                    "Agent keys are issued by the enterprise identity provider in this environment; "
                            + "EdrakQi signs keys only where it is the issuer (local-jwt).");
        }
        if (command.agentId() == null || !command.agentId().matches("[A-Za-z0-9][A-Za-z0-9._-]{1,79}")) {
            throw new IllegalArgumentException(
                    "An agent id is 2–80 characters of letters, digits, dots, underscores and hyphens.");
        }
        if (command.function() == null || command.function().isBlank()) {
            throw new IllegalArgumentException("The function the agent acts for is required.");
        }
        if (command.purpose() == null || command.purpose().isBlank()) {
            throw new IllegalArgumentException("Say what the key is for; the list is reviewed by people.");
        }
        var scopes = command.scopes() == null || command.scopes().isEmpty()
                ? List.of(CallerIdentity.SCOPE_READ, CallerIdentity.SCOPE_PROPOSE)
                : command.scopes().stream().map(String::trim).distinct().toList();
        for (var scope : scopes) {
            if (!GRANTABLE.contains(scope)) {
                throw new IllegalArgumentException(
                        ("'%s' cannot be granted to an agent. An agent may read and propose; it may "
                                + "never validate (section 2), and a key cannot grant what its holder's "
                                + "kind forbids.").formatted(scope));
            }
        }
        var ttl = command.ttl() == null ? DEFAULT_TTL : command.ttl();
        if (ttl.isNegative() || ttl.isZero() || ttl.compareTo(MAX_TTL) > 0) {
            throw new IllegalArgumentException("A key lives between one minute and thirty days.");
        }
        var clearance = command.clearance() == null ? Classification.INTERNAL : command.clearance();

        var now = clock.instant();
        var expires = now.plus(ttl);
        var jti = UUID.randomUUID();
        var subject = command.agentId() + "@agents.edrak";
        var function = command.function().trim().toUpperCase();
        var key = repository.save(new AgentKey(nextPublicId(), jti, command.agentId(), subject, function,
                clearance, scopes, command.purpose().trim(), caller.subject(), now, expires));

        var relationship = command.relationship() == null ? com.isc.edrak.security.IssuedAgentClaims.NONE : command.relationship();
        var claims = new JWTClaimsSet.Builder()
                .subject(subject)
                .issuer(ISSUER)
                .jwtID(jti.toString())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(expires))
                .claim("agent_id", command.agentId())
                .claim("function", function)
                .claim("clearance", clearance.name())
                .claim("scope", String.join(" ", scopes));
        // ARP-001 §3.2 / ruling 6: relationship claims are issued, never asserted.
        if (relationship.agentClass() != null) {
            claims.claim(com.isc.edrak.security.IssuedAgentClaims.CLAIM_AGENT_CLASS, relationship.agentClass());
        }
        if (relationship.actingForType() != null) {
            claims.claim(com.isc.edrak.security.IssuedAgentClaims.CLAIM_ACTING_FOR_TYPE, relationship.actingForType());
        }
        if (relationship.actingForId() != null) {
            claims.claim(com.isc.edrak.security.IssuedAgentClaims.CLAIM_ACTING_FOR, relationship.actingForId());
        }
        if (relationship.tenant() != null) {
            claims.claim(com.isc.edrak.security.IssuedAgentClaims.CLAIM_TENANT, relationship.tenant());
        }
        var token = sign(localJwt.secret(), claims.build());

        auditService.recordAllowed(caller, ACTION_ISSUE, OBJECT_AGENT_KEY, key.getId(), key.getPublicId(),
                null, Map.of("agentId", command.agentId(), "function", function,
                        "clearance", clearance.name(), "scopes", scopes,
                        "expiresAt", expires.toString(), "purpose", key.getPurpose()));
        return new IssuedKey(key, token);
    }

    @Transactional
    public AgentKey revoke(String publicId, String reason, CallerIdentity caller) {
        requireIssuingAuthority(caller);
        var key = repository.findByPublicId(publicId)
                .orElseThrow(() -> new AgentKeyNotFoundException(publicId));
        if (key.getRevokedAt() == null) {
            key.revoke(caller.subject(), clock.instant(),
                    reason == null || reason.isBlank() ? "revoked" : reason.trim());
        }
        auditService.recordAllowed(caller, ACTION_REVOKE, OBJECT_AGENT_KEY, key.getId(), key.getPublicId(),
                null, Map.of("agentId", key.getAgentId(), "reason", key.getRevocationReason()));
        return key;
    }

    @Transactional(readOnly = true)
    public List<AgentKey> all() {
        return repository.findAllByOrderByIssuedAtDesc();
    }

    /** Whether a presented token's jti still names a live key. Unknown jtis (tokens minted elsewhere) pass. */
    @Transactional(readOnly = true)
    public boolean isRevoked(String jti) {
        if (jti == null) {
            return false;
        }
        try {
            return repository.findByJti(UUID.fromString(jti))
                    .map(key -> key.getRevokedAt() != null)
                    .orElse(false);
        } catch (IllegalArgumentException notAUuid) {
            return false;
        }
    }

    private void requireIssuingAuthority(CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            auditService.recordDenied(caller, ACTION_ISSUE, OBJECT_AGENT_KEY, null, null, null,
                    Map.of("reason", "issuing an agent key requires a human validator"));
            throw new NotAuthorizedException(
                    "Issuing or revoking an agent key requires a human identity holding the "
                            + "edrak.validate scope. An agent may not mint agents.");
        }
    }

    private String sign(String secret, JWTClaimsSet claims) {
        try {
            var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
            return jwt.serialize();
        } catch (Exception failure) {
            throw new IllegalStateException("Could not sign the agent key.", failure);
        }
    }

    private String nextPublicId() {
        return "KEY-%08d".formatted(repository.count() + 1);
    }
}
