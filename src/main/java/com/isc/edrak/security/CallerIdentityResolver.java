package com.isc.edrak.security;

import com.isc.edrak.common.Classification;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Maps the MCP/OIDC machine or human identity onto Edrak's authorization model
 * (section 16.1). Claims are the contract between the enterprise identity
 * provider and Edrak; unknown or absent claims degrade to the least privilege.
 */
@Component
public class CallerIdentityResolver {

    static final String CLAIM_AGENT_ID = "agent_id";
    static final String CLAIM_FUNCTION = "function";
    static final String CLAIM_CLEARANCE = "clearance";
    static final String CLAIM_SCOPE = "scope";

    /**
     * A request may ask to be answered as if its caller were cleared no higher than this (F-014): the console chat
     * sends it on the tools it calls on EdrakQi's own MCP when the model it will show the answers to runs outside ISC.
     * It only ever lowers a clearance — anyone may read less than they are entitled to — and a value that is not a
     * classification lowers it to PUBLIC, the least, rather than being ignored.
     */
    public static final String HEADER_CLEARANCE_CEILING = "X-Edrak-Clearance-Ceiling";

    public CallerIdentity current() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new IllegalStateException("No authenticated caller in context.");
        }
        return resolve(authentication);
    }

    /**
     * The relationship claims of the current credential (ARP-001 §3.2), as
     * issued. Empty when the credential carries none — a plain read/propose
     * key, or a human token.
     */
    public IssuedAgentClaims currentAgentClaims() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken token)) {
            return IssuedAgentClaims.NONE;
        }
        var jwt = token.getToken();
        return new IssuedAgentClaims(
                blankToNull(jwt.getClaimAsString(IssuedAgentClaims.CLAIM_AGENT_CLASS)),
                blankToNull(jwt.getClaimAsString(IssuedAgentClaims.CLAIM_ACTING_FOR_TYPE)),
                blankToNull(jwt.getClaimAsString(IssuedAgentClaims.CLAIM_ACTING_FOR)),
                blankToNull(jwt.getClaimAsString(IssuedAgentClaims.CLAIM_TENANT)),
                principals(jwt));
    }

    /**
     * Whom the actor may represent, as the provider states it: a list claim,
     * or one value, or a space- or comma-separated string — identity
     * providers differ and none of them is wrong. Absent means the provider
     * says nothing about eligibility, which permits nothing and refuses
     * nothing (ADR-049 ruling, decision 3).
     */
    private static java.util.List<String> principals(org.springframework.security.oauth2.jwt.Jwt jwt) {
        var raw = jwt.getClaim(IssuedAgentClaims.CLAIM_AUTHORIZED_PRINCIPALS);
        if (raw == null) {
            return java.util.List.of();
        }
        if (raw instanceof java.util.Collection<?> many) {
            return many.stream().map(String::valueOf).map(String::trim).filter(v -> !v.isEmpty()).distinct().toList();
        }
        return java.util.Arrays.stream(String.valueOf(raw).split("[ ,]+"))
                .map(String::trim).filter(v -> !v.isEmpty()).distinct().toList();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    public CallerIdentity resolve(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken token)) {
            throw new IllegalStateException(
                    "Unsupported authentication type: " + authentication.getClass().getName());
        }
        var jwt = token.getToken();
        var agentId = jwt.getClaimAsString(CLAIM_AGENT_ID);
        return new CallerIdentity(
                jwt.getSubject(),
                agentId == null || agentId.isBlank() ? ActorType.HUMAN : ActorType.AGENT,
                agentId,
                function(jwt),
                withinAskedCeiling(clearance(jwt)),
                scopes(jwt));
    }

    private String function(Jwt jwt) {
        var function = jwt.getClaimAsString(CLAIM_FUNCTION);
        return function == null || function.isBlank() ? "UNASSIGNED" : function.trim().toUpperCase();
    }

    /** The clearance, lowered to the ceiling the current request asks for ({@link #HEADER_CLEARANCE_CEILING}); never raised. */
    static Classification withinAskedCeiling(Classification clearance) {
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)) {
            return clearance;
        }
        var asked = servlet.getRequest().getHeader(HEADER_CLEARANCE_CEILING);
        if (asked == null || asked.isBlank()) {
            return clearance;
        }
        Classification ceiling;
        try {
            ceiling = Classification.valueOf(asked.strip().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException unreadable) {
            ceiling = Classification.PUBLIC;
        }
        return clearance.isAtLeastAsSensitiveAs(ceiling) ? ceiling : clearance;
    }

    private Classification clearance(Jwt jwt) {
        var claim = jwt.getClaimAsString(CLAIM_CLEARANCE);
        if (claim == null || claim.isBlank()) {
            return Classification.PUBLIC;
        }
        try {
            return Classification.valueOf(claim.trim().toUpperCase());
        } catch (IllegalArgumentException exception) {
            return Classification.PUBLIC;
        }
    }

    private Set<String> scopes(Jwt jwt) {
        var raw = jwt.getClaim(CLAIM_SCOPE);
        if (raw instanceof String scopeString) {
            return new LinkedHashSet<>(Arrays.asList(scopeString.split(" ")));
        }
        if (raw instanceof List<?> list) {
            var scopes = new LinkedHashSet<String>();
            list.forEach(entry -> scopes.add(String.valueOf(entry)));
            return scopes;
        }
        return Set.of();
    }
}
