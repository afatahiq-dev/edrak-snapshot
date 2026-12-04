package com.isc.edrak.channel;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.RefusedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Accounts in the identity provider, through EdrakQi's own confidential client {@code edrak-accounts} (ADR-049
 * amendment 2, decisions 8 to 10). Its service account holds only {@code manage-users}, {@code view-users} and
 * {@code query-users} in {@code realm-management}, so this class can create a person, give them the realm role
 * {@code member} and set their password, and nothing else.
 *
 * <p>A token is fetched per operation: approvals and activations are rare, and a cached admin token is one more
 * secret living in memory. Neither the client secret nor a password is ever logged or put in an exception message.
 */
@Component
public class KeycloakAccounts {

    /** The realm role every account EdrakQi creates carries (deploy/keycloak/realm-setup.sh). */
    public static final String MEMBER_ROLE = "member";
    /** The realm role the {@code edrak.validate} scope is mapped to: a person who may confirm holds it too. */
    public static final String VALIDATOR_ROLE = "validator";

    private static final Logger log = LoggerFactory.getLogger(KeycloakAccounts.class);

    private final ChannelProperties.Keycloak keycloak;
    private final RestClient client;

    @org.springframework.beans.factory.annotation.Autowired
    public KeycloakAccounts(ChannelProperties properties) {
        this(properties, RestClient.builder().requestFactory(timeouts()));
    }

    KeycloakAccounts(ChannelProperties properties, RestClient.Builder builder) {
        this.keycloak = properties.keycloak();
        this.client = builder.build();
    }

    /** Whether every part of the client is configured ({@code EDRAK_ACCOUNTS_KEYCLOAK_*}). */
    public boolean configured() {
        return keycloak.configured();
    }

    /**
     * Creates an enabled user with no password, carrying the two attributes EdrakQi's claims are mapped from, and
     * gives it the realm role {@code member}. Answers the user's id, which is the {@code sub} of every token the
     * person will hold.
     */
    public String create(String username, String displayName, String functionCode, Classification clearance) {
        return create(username, displayName, null, functionCode, clearance, false);
    }

    /**
     * As above, for a person added in the console (ADR-085): with their email when given, and the realm role
     * {@code validator} as well when they may confirm, which is what gives their token {@code edrak.validate}.
     */
    public String create(String username, String displayName, String email, String functionCode,
                         Classification clearance, boolean validator) {
        var token = adminToken();
        var user = new LinkedHashMap<String, Object>();
        user.put("username", username);
        user.put("firstName", displayName);
        if (email != null) {
            user.put("email", email);
        }
        user.put("enabled", true);
        user.put("attributes", Map.of("edrak_function", List.of(functionCode), "edrak_clearance", List.of(clearance.name())));
        java.net.URI location;
        try {
            location = client.post().uri(admin("/users")).headers(h -> h.setBearerAuth(token))
                    .contentType(MediaType.APPLICATION_JSON).body(user).retrieve().toBodilessEntity()
                    .getHeaders().getLocation();
        } catch (HttpClientErrorException.Conflict taken) {
            throw new RefusedException("USERNAME_TAKEN", 409, "The username «" + username + "» is already taken in "
                    + "the identity provider.", "Choose another username and approve again.");
        } catch (RestClientException failure) {
            throw unavailable("create the account", failure);
        }
        var path = location == null ? "" : location.getPath();
        var id = path.substring(path.lastIndexOf('/') + 1);
        if (id.isBlank()) {
            throw new RefusedException("ACCOUNT_PROVISIONING_FAILED", 502, "The identity provider created the account "
                    + "but did not say its id.", "Look the user up in the realm and remove it, then approve again.");
        }
        try {
            assignRoles(token, id, validator ? List.of(MEMBER_ROLE, VALIDATOR_ROLE) : List.of(MEMBER_ROLE));
        } catch (RuntimeException failure) {
            delete(id);
            throw failure;
        }
        log.info("Account {} created in realm {} as {} ({}, {}{})", username, keycloak.realm(), id, functionCode,
                clearance, validator ? ", validator" : "");
        return id;
    }

    /** Sets the person's password, not temporary: they chose it themselves on the activation page. */
    public void setPassword(String userId, String password) {
        var token = adminToken();
        try {
            client.put().uri(admin("/users/" + userId + "/reset-password")).headers(h -> h.setBearerAuth(token))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("type", "password", "value", password, "temporary", false))
                    .retrieve().toBodilessEntity();
        } catch (HttpClientErrorException.BadRequest refused) {
            // The realm's password policy said no; its words are about the policy, never the password itself.
            throw new RefusedException("PASSWORD_REFUSED", 422, "The identity provider refused this password: "
                    + policyWords(refused) + ".", "Choose another password.");
        } catch (RestClientException failure) {
            throw unavailable("set the password", failure);
        }
        log.info("Password set for account {} in realm {}", userId, keycloak.realm());
    }

    /** Removes an account EdrakQi created and could not record; best effort, a failure is logged for a person. */
    public void delete(String userId) {
        try {
            var token = adminToken();
            client.delete().uri(admin("/users/" + userId)).headers(h -> h.setBearerAuth(token))
                    .retrieve().toBodilessEntity();
            log.warn("Account {} removed from realm {}: it was created but its grant was not recorded", userId,
                    keycloak.realm());
        } catch (RuntimeException failure) {
            log.error("Account {} in realm {} was created but its grant was not recorded, and removing it failed ({}): "
                    + "remove it by hand", userId, keycloak.realm(), failure.getClass().getSimpleName());
        }
    }

    // ---- the calls ----------------------------------------------------------

    /**
     * The realm roles named, read from the roles the user may still be given rather than from
     * {@code roles/<name>}: reading a realm role by name asks for {@code view-realm}, which this client deliberately
     * does not hold, while the user's available roles are read with {@code view-users}.
     */
    private void assignRoles(String token, String userId, List<String> names) {
        JsonNode available;
        try {
            available = client.get().uri(admin("/users/" + userId + "/role-mappings/realm/available"))
                    .headers(h -> h.setBearerAuth(token)).retrieve().body(JsonNode.class);
        } catch (RestClientException failure) {
            throw unavailable("read the realm roles", failure);
        }
        var roles = new java.util.ArrayList<Map<String, String>>();
        for (var name : names) {
            JsonNode found = null;
            if (available != null) {
                for (var role : available) {
                    if (name.equals(role.path("name").asString(null))) {
                        found = role;
                    }
                }
            }
            if (found == null) {
                throw new RefusedException("ACCOUNT_PROVISIONING_FAILED", 502, "The realm has no role «" + name
                        + "» to give the account.", "Run deploy/keycloak/realm-setup.sh, which creates it.");
            }
            roles.add(Map.of("id", found.path("id").asString(""), "name", name));
        }
        try {
            client.post().uri(admin("/users/" + userId + "/role-mappings/realm")).headers(h -> h.setBearerAuth(token))
                    .contentType(MediaType.APPLICATION_JSON).body(roles).retrieve().toBodilessEntity();
        } catch (RestClientException failure) {
            throw unavailable("give the account the role(s) " + String.join(", ", names), failure);
        }
    }

    /** A client-credentials token for {@code edrak-accounts}. */
    private String adminToken() {
        if (!configured()) {
            throw notConfigured();
        }
        var form = "grant_type=client_credentials&client_id=" + enc(keycloak.clientId()) + "&client_secret="
                + enc(keycloak.clientSecret());
        JsonNode body;
        try {
            body = client.post().uri(base() + "/realms/" + keycloak.realm() + "/protocol/openid-connect/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve().body(JsonNode.class);
        } catch (RestClientException failure) {
            throw unavailable("sign in as " + keycloak.clientId(), failure);
        }
        var token = body == null ? null : body.path("access_token").asString(null);
        if (token == null || token.isBlank()) {
            throw new RefusedException("ACCOUNT_PROVISIONING_FAILED", 502, "The identity provider issued no token to "
                    + keycloak.clientId() + ".", "Check the client and its secret (deploy/keycloak/edrak-accounts-client.sh).");
        }
        return token;
    }

    /** An approval waits on these calls; an identity provider that does not answer is not waited on for long. */
    private static org.springframework.http.client.SimpleClientHttpRequestFactory timeouts() {
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(java.time.Duration.ofSeconds(10));
        factory.setReadTimeout(java.time.Duration.ofSeconds(20));
        return factory;
    }

    static RefusedException notConfigured() {
        return new RefusedException("ACCOUNT_PROVISIONING_NOT_CONFIGURED", 409, "Account provisioning is not "
                + "configured: EdrakQi has no client in the identity provider to create the account with, so nothing "
                + "was created.", "The owner runs deploy/keycloak/edrak-accounts-client.sh on the server and sets "
                + "EDRAK_ACCOUNTS_KEYCLOAK_* (ADR-049 amendment 2, decision 10).");
    }

    private static RefusedException unavailable(String what, RestClientException failure) {
        // The status only: a response body may echo what was sent.
        var status = failure instanceof org.springframework.web.client.RestClientResponseException r
                ? " (HTTP " + r.getStatusCode().value() + ")" : "";
        return new RefusedException("ACCOUNT_PROVISIONING_FAILED", 502, "The identity provider did not let EdrakQi "
                + what + status + ".", "Try again; if it persists, check the edrak-accounts client and its roles.");
    }

    private static String policyWords(HttpClientErrorException refused) {
        try {
            var body = new tools.jackson.databind.ObjectMapper().readTree(refused.getResponseBodyAsString());
            var said = body.path("error_description").asString(body.path("error").asString(""));
            return said.isBlank() ? "it does not meet the realm's password policy" : said;
        } catch (RuntimeException unreadable) {
            return "it does not meet the realm's password policy";
        }
    }

    private String admin(String path) {
        return base() + "/admin/realms/" + keycloak.realm() + path;
    }

    private String base() {
        var b = keycloak.baseUrl().strip();
        return b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
