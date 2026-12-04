package com.isc.edrak.access;

import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Deployed environments: the enterprise IdP issues the chat's agent token by
 * exchanging the person's own bearer (RFC 8693, Keycloak's standard token
 * exchange). The chat client is registered at the IdP with the agent claims
 * fixed ({@code agent_id}, {@code agent_class: HUMAN_MEDIATED_AGENT},
 * {@code acting_for_type: HUMAN}) and {@code acting_for} mapped from the
 * user; its default scopes are read and propose — validate is not among
 * them and cannot be requested. Nothing is minted here; nothing to revoke.
 */
public class TokenExchangeChatCredentials implements ChatAgentCredentials {

    private static final Logger log = LoggerFactory.getLogger(TokenExchangeChatCredentials.class);
    private static final String GRANT = "urn:ietf:params:oauth:grant-type:token-exchange";
    private static final String ACCESS_TOKEN = "urn:ietf:params:oauth:token-type:access_token";

    private final RestClient client;
    private final String tokenUrl;
    private final String clientId;
    private final String clientSecret;

    public TokenExchangeChatCredentials(RestClient.Builder builder, String tokenUrl, String clientId, String clientSecret) {
        this.client = builder.build();
        this.tokenUrl = tokenUrl;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
    }

    @Override
    public Credential issue(String chatId, CallerIdentity caller, String purpose) {
        var subjectToken = currentBearer();
        var form = new LinkedHashMap<String, String>();
        form.put("grant_type", GRANT);
        form.put("client_id", clientId);
        form.put("client_secret", clientSecret);
        form.put("subject_token", subjectToken);
        form.put("subject_token_type", ACCESS_TOKEN);
        form.put("requested_token_type", ACCESS_TOKEN);
        JsonNode body;
        try {
            body = client.post().uri(tokenUrl)
                    .contentType(org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED)
                    .body(encode(form)).retrieve().body(JsonNode.class);
        } catch (RestClientException failure) {
            throw new IllegalStateException("The identity provider refused to issue the chat's agent token by exchange: "
                    + failure.getMessage(), failure);
        }
        var token = body == null ? null : body.path("access_token").asText(null);
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("The identity provider returned no token for the chat's exchange.");
        }
        var claims = claimsOf(token);
        var agentId = claims.path("agent_id").asText(null);
        if (agentId == null || agentId.isBlank()) {
            throw new IllegalStateException("The exchanged chat token carries no agent_id; the chat client at the IdP must map one.");
        }
        var scope = " " + claims.path("scope").asText("") + " ";
        if (scope.contains(" " + CallerIdentity.SCOPE_VALIDATE + " ")) {
            throw new IllegalStateException("The exchanged chat token carries the validate scope; a chat agent may never hold it (ARP-001 §7.5).");
        }
        log.info("Console chat {} credential issued by the IdP by exchange: agent {} acting for {}", chatId, agentId,
                claims.path("acting_for").asText("?"));
        return new Credential(token, agentId, claims.path("sub").asText(caller.subject()), null);
    }

    @Override
    public void revoke(Credential credential, String reason, CallerIdentity caller) {
        // Issued by the IdP with its own lifetime; nothing of ours to revoke.
    }

    @Override
    public String kind() {
        return "idp-token-exchange";
    }

    private static String currentBearer() {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken jwt) {
            return jwt.getToken().getTokenValue();
        }
        throw new IllegalStateException("A chat is opened by a person presenting a bearer from the identity provider.");
    }

    private static String encode(Map<String, String> form) {
        var sb = new StringBuilder();
        form.forEach((k, v) -> {
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(java.net.URLEncoder.encode(k, java.nio.charset.StandardCharsets.UTF_8)).append('=')
                    .append(java.net.URLEncoder.encode(v, java.nio.charset.StandardCharsets.UTF_8));
        });
        return sb.toString();
    }

    static JsonNode claimsOf(String token) {
        var parts = token.split("\\.");
        var payload = new String(Base64.getUrlDecoder().decode(parts[1]), java.nio.charset.StandardCharsets.UTF_8);
        return new tools.jackson.databind.ObjectMapper().readTree(payload);
    }
}
