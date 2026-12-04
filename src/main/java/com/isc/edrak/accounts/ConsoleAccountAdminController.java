package com.isc.edrak.accounts;

import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Who may sign in to the console (ADR-051): a super admin ({@code edrak.admin})
 * lists, adds, changes, resets, unlocks, deactivates and reactivates console
 * accounts. The scope is checked by the service, not here; this class only
 * translates between HTTP and {@link ConsoleAccounts}.
 *
 * <p>Mapped only when console accounts are enabled.
 */
@RestController
@RequestMapping("/api/v1/admin/console-accounts")
@ConditionalOnProperty(prefix = "edrak.console.accounts", name = "enabled", havingValue = "true")
public class ConsoleAccountAdminController {

    private final ConsoleAccounts accounts;
    private final CallerIdentityResolver callerResolver;

    public ConsoleAccountAdminController(ConsoleAccounts accounts, CallerIdentityResolver callerResolver) {
        this.accounts = accounts;
        this.callerResolver = callerResolver;
    }

    /**
     * @param googleAllowed absent means false (a boxed type: Jackson 3 refuses a missing primitive)
     * @param password      initial password, or absent for a Google-only account
     */
    public record CreateRequest(@NotBlank String username, @NotBlank String displayName, String email,
                                Boolean googleAllowed, String password, @NotBlank String function,
                                @NotNull Classification clearance, List<String> scopes) {
        ConsoleAccounts.NewAccount toNewAccount() {
            return new ConsoleAccounts.NewAccount(username, displayName, email,
                    Boolean.TRUE.equals(googleAllowed), password, function,
                    clearance, scopes == null ? Set.of() : scopesOf(scopes));
        }

        /** Never the password: a request record's default toString is what a log line or an exception would print. */
        @Override
        public String toString() {
            return "CreateRequest[username=" + username + ", password=" + (password == null ? "absent" : "***") + "]";
        }
    }

    /** Absent fields are left as they are. */
    public record UpdateRequest(String displayName, String email, Boolean googleAllowed, String function,
                                Classification clearance, List<String> scopes) {
        ConsoleAccounts.AccountChange toChange() {
            return new ConsoleAccounts.AccountChange(displayName, email, googleAllowed, function, clearance,
                    scopes == null ? null : scopesOf(scopes));
        }
    }

    public record PasswordRequest(@NotBlank String password) {
        @Override
        public String toString() {
            return "PasswordRequest[password=***]";
        }
    }

    /** A null in the list is a bad request, not a 500 from Set.copyOf. */
    private static Set<String> scopesOf(List<String> scopes) {
        if (scopes.stream().anyMatch(s -> s == null || s.isBlank())) {
            throw new IllegalArgumentException("scopes: an empty scope is not a scope.");
        }
        return Set.copyOf(scopes);
    }

    /** The ADR-051 {@code Account}: never a hash, never a password. */
    public record AccountResponse(UUID id, String username, String displayName, String email, boolean googleAllowed,
                                  boolean hasPassword, boolean mustChangePassword, String function, String clearance,
                                  List<String> scopes, boolean active, String lockedUntil, String createdAt,
                                  String createdBy, String lastSignInAt, String lastSignInMethod) {
        static AccountResponse from(ConsoleAccount a) {
            return new AccountResponse(a.id(), a.username(), a.displayName(), a.email(), a.googleAllowed(),
                    a.hasPassword(), a.mustChangePassword(), a.function(),
                    a.clearance() == null ? null : a.clearance().name(), sorted(a.scopes()), a.active(),
                    iso(a.lockedUntil()), iso(a.createdAt()), a.createdBy(), iso(a.lastSignInAt()),
                    a.lastSignInMethod());
        }

        private static String iso(Instant instant) {
            return instant == null ? null : instant.toString();
        }

        private static List<String> sorted(Collection<String> scopes) {
            return scopes == null ? List.of() : scopes.stream().sorted().toList();
        }
    }

    @GetMapping
    public List<AccountResponse> list() {
        return accounts.list(callerResolver.current()).stream().map(AccountResponse::from).toList();
    }

    @GetMapping("/{id}")
    public AccountResponse get(@PathVariable UUID id) {
        return AccountResponse.from(accounts.get(id, callerResolver.current()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse create(@Valid @RequestBody CreateRequest request) {
        return AccountResponse.from(accounts.create(request.toNewAccount(), callerResolver.current()));
    }

    @PutMapping("/{id}")
    public AccountResponse update(@PathVariable UUID id, @Valid @RequestBody UpdateRequest request) {
        return AccountResponse.from(accounts.update(id, request.toChange(), callerResolver.current()));
    }

    @PostMapping("/{id}/password")
    public AccountResponse resetPassword(@PathVariable UUID id, @Valid @RequestBody PasswordRequest request) {
        return AccountResponse.from(accounts.resetPassword(id, request.password(), callerResolver.current()));
    }

    @PostMapping("/{id}/deactivate")
    public AccountResponse deactivate(@PathVariable UUID id) {
        return AccountResponse.from(accounts.deactivate(id, callerResolver.current()));
    }

    @PostMapping("/{id}/reactivate")
    public AccountResponse reactivate(@PathVariable UUID id) {
        return AccountResponse.from(accounts.reactivate(id, callerResolver.current()));
    }

    @PostMapping("/{id}/unlock")
    public AccountResponse unlock(@PathVariable UUID id) {
        return AccountResponse.from(accounts.unlock(id, callerResolver.current()));
    }
}
