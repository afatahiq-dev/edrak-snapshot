package com.isc.edrak.accounts;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * {@link ConsoleAccounts} on the {@code console_account} table (ADR-051, V068).
 *
 * <p>Plain JDBC rather than JPA: the table is small, the statements that matter
 * (counting a failure, finding the active super admins under lock) are single
 * SQL statements whose atomicity is the point, and an entity would invite
 * loading a password hash into places that should never hold one. The hash
 * never leaves this class; {@link ConsoleAccount} has no field for it.
 *
 * <p>Every change is written together with its audit row in one transaction
 * ({@code recordAllowed} is {@code MANDATORY}). Refusals are audited through
 * {@code recordDenied}, which commits on its own, so a refusal is on record
 * even though nothing else was written.
 */
@Service
public class PersistentConsoleAccounts implements ConsoleAccounts {

    /** BCrypt cost: ADR-051 §5. Roughly a quarter second per check on a server core. */
    private static final int BCRYPT_STRENGTH = 12;
    /** BCrypt reads at most 72 bytes; a longer password would silently be a shorter one. */
    private static final int MAX_PASSWORD_BYTES = 72;
    private static final Pattern USERNAME = Pattern.compile("[a-z0-9._@+-]{3,64}");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");
    private static final int MAX_EMAIL = 254;
    private static final int MAX_DISPLAY_NAME = 200;
    private static final int MAX_FUNCTION = 64;
    /**
     * How long a {@link #tokenStillValid} answer is reused. Below the contract's 30 seconds with room
     * to spare, because writes on another node (there is none today) would not invalidate this one's cache.
     */
    private static final Duration VALIDITY_CACHE_TTL = Duration.ofSeconds(20);
    /** The audit subject of a refusal for a username that matches nobody. The attempt is in the detail. */
    static final String UNKNOWN_SUBJECT = "unknown";
    static final String READ_DENIED_ACTION = "CONSOLE_ACCOUNT_READ";

    private static final String COLUMNS = """
            id, username, display_name, email, google_allowed, password_hash, must_change_password, function_code,
            clearance, scopes, active, failed_attempts, locked_until, tokens_valid_after, created_at, created_by,
            last_sign_in_at, last_sign_in_method""";

    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final Clock clock;
    private final ConsoleAccountProperties properties;
    private final TransactionTemplate tx;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(BCRYPT_STRENGTH);
    /**
     * Compared against when the username matches nobody (or the account has no password), so that
     * answering "no such person" costs the same BCrypt work as answering "wrong password". Computed
     * once: encoding is as slow as matching, and doing it per attempt would double the cost of a miss.
     */
    private final String dummyHash;
    private final Map<String, CachedValidity> validity = new ConcurrentHashMap<>();

    public PersistentConsoleAccounts(JdbcTemplate jdbc, AuditService audit, Clock clock,
                                     ConsoleAccountProperties properties, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
        this.properties = properties;
        this.tx = new TransactionTemplate(transactions);
        this.dummyHash = encoder.encode(UUID.randomUUID().toString());
    }

    /** One row as stored: the account the world may see, and what only this class reads. */
    private record Row(ConsoleAccount account, String passwordHash, int failedAttempts) {
    }

    private record CachedValidity(boolean active, Instant tokensValidAfter, Instant expiresAt) {
    }

    // ── administration ───────────────────────────────────────────────────

    @Override
    public List<ConsoleAccount> list(CallerIdentity caller) {
        requireAdmin(caller, READ_DENIED_ACTION, null);
        return jdbc.query("SELECT " + COLUMNS + " FROM console_account ORDER BY username", this::mapRow)
                .stream().map(Row::account).toList();
    }

    @Override
    public ConsoleAccount get(UUID id, CallerIdentity caller) {
        requireAdmin(caller, READ_DENIED_ACTION, id);
        return find(id, false).orElseThrow(() -> new ConsoleAccountNotFoundException(id)).account();
    }

    @Override
    public ConsoleAccount create(NewAccount account, CallerIdentity caller) {
        requireAdmin(caller, ACTION_CREATED, null);
        if (account == null) {
            throw new IllegalArgumentException("account: required.");
        }
        var username = username(account.username());
        var displayName = displayName(account.displayName());
        var email = email(account.email());
        var function = function(account.function());
        var clearance = clearance(account.clearance());
        var scopes = scopes(account.scopes());
        String hash = null;
        if (account.password() != null) {
            checkPolicy("password", account.password(), username);
            hash = encoder.encode(account.password());
        }
        requireSignInPossible(hash != null, account.googleAllowed(), email);

        var id = UUID.randomUUID();
        var now = now();
        var passwordHash = hash;
        try {
            tx.executeWithoutResult(status -> {
                jdbc.update("""
                                INSERT INTO console_account (id, username, display_name, email, google_allowed, password_hash,
                                    must_change_password, password_changed_at, function_code, clearance, scopes, active,
                                    failed_attempts, tokens_valid_after, created_at, created_by, updated_at, updated_by)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, true, 0, ?, ?, ?, ?, ?)
                                """,
                        id, username, displayName, email, account.googleAllowed(), passwordHash,
                        // An initial password was chosen by someone else: the person replaces it at first sign-in.
                        passwordHash != null, passwordHash == null ? null : ts(now), function, clearance.name(),
                        scopes.toArray(String[]::new), ts(now), ts(now), caller.subject(), ts(now), caller.subject());
                var detail = detail("username", username, "displayName", displayName, "email", email,
                        "googleAllowed", account.googleAllowed(), "hasPassword", passwordHash != null,
                        "function", function, "clearance", clearance.name(), "scopes", List.copyOf(scopes));
                audit.recordAllowed(caller, ACTION_CREATED, OBJECT_TYPE, id, null, null, detail);
            });
        } catch (DuplicateKeyException e) {
            throw conflictFor(e, username, email);
        } finally {
            validity.remove(username);
        }
        return find(id, false).orElseThrow().account();
    }

    @Override
    public ConsoleAccount update(UUID id, AccountChange change, CallerIdentity caller) {
        requireAdmin(caller, ACTION_UPDATED, id);
        if (change == null) {
            throw new IllegalArgumentException("change: required.");
        }
        // Validated before any lock is taken: a bad request should not wait behind someone else's.
        var displayName = change.displayName() == null ? null : displayName(change.displayName());
        var function = change.function() == null ? null : function(change.function());
        var scopes = change.scopes() == null ? null : scopes(change.scopes());
        var emailGiven = change.email() != null;
        var email = emailGiven ? email(change.email()) : null;

        String[] username = new String[1];
        try {
            return write(username, () -> tx.execute(status -> {
                var current = lockedRow(id);
                var before = current.account();
                username[0] = before.username();
                var newDisplayName = displayName == null ? before.displayName() : displayName;
                var newEmail = emailGiven ? email : before.email();
                var newGoogle = change.googleAllowed() == null ? before.googleAllowed() : change.googleAllowed();
                var newFunction = function == null ? before.function() : function;
                var newClearance = change.clearance() == null ? before.clearance() : change.clearance();
                var newScopes = scopes == null ? before.scopes() : scopes;
                requireSignInPossible(current.passwordHash() != null, newGoogle, newEmail);

                if (before.isSuperAdmin() && !newScopes.contains(SCOPE_ADMIN)) {
                    guardOwnAccount(before, caller, "remove edrak.admin from");
                    guardLastSuperAdmin(before, "demoted");
                }

                var changed = new TreeSet<String>();
                if (!newDisplayName.equals(before.displayName())) changed.add("displayName");
                if (!Objects.equals(newEmail, before.email())) changed.add("email");
                if (newGoogle != before.googleAllowed()) changed.add("googleAllowed");
                boolean endsSessions = false;
                if (!newFunction.equals(before.function())) { changed.add("function"); endsSessions = true; }
                if (newClearance != before.clearance()) { changed.add("clearance"); endsSessions = true; }
                if (!newScopes.equals(before.scopes())) { changed.add("scopes"); endsSessions = true; }
                if (changed.isEmpty()) {
                    return before;
                }
                var now = now();
                // What a token carries changed: every token already issued carries the old answer.
                jdbc.update("""
                                UPDATE console_account SET display_name = ?, email = ?, google_allowed = ?, function_code = ?,
                                    clearance = ?, scopes = ?, tokens_valid_after = CASE WHEN ? THEN ? ELSE tokens_valid_after END,
                                    updated_at = ?, updated_by = ?
                                WHERE id = ?
                                """,
                        newDisplayName, newEmail, newGoogle, newFunction, newClearance.name(),
                        new TreeSet<>(newScopes).toArray(String[]::new), endsSessions, ts(now), ts(now),
                        caller.subject(), id);
                audit.recordAllowed(caller, ACTION_UPDATED, OBJECT_TYPE, id, null, null,
                        detail("username", before.username(), "changed", List.copyOf(changed),
                                "displayName", newDisplayName, "email", newEmail, "googleAllowed", newGoogle,
                                "function", newFunction, "clearance", newClearance.name(),
                                "scopes", List.copyOf(new TreeSet<>(newScopes)), "sessionsEnded", endsSessions));
                return find(id, false).orElseThrow().account();
            }));
        } catch (DuplicateKeyException e) {
            throw conflictFor(e, null, email);
        }
    }

    @Override
    public ConsoleAccount resetPassword(UUID id, String newPassword, CallerIdentity caller) {
        requireAdmin(caller, ACTION_PASSWORD_RESET, id);
        // The policy names the username, so the row is read first; the hash is computed outside the
        // transaction so a quarter second of BCrypt never holds the row lock.
        var target = find(id, false).orElseThrow(() -> new ConsoleAccountNotFoundException(id)).account();
        checkPolicy("password", newPassword, target.username());
        var hash = encoder.encode(newPassword);
        String[] username = {target.username()};
        return write(username, () -> tx.execute(status -> {
            var before = lockedRow(id).account();
            var now = now();
            jdbc.update("""
                    UPDATE console_account SET password_hash = ?, must_change_password = true, password_changed_at = ?,
                        failed_attempts = 0, locked_until = NULL, tokens_valid_after = ?, updated_at = ?, updated_by = ?
                    WHERE id = ?
                    """, hash, ts(now), ts(now), ts(now), caller.subject(), id);
            audit.recordAllowed(caller, ACTION_PASSWORD_RESET, OBJECT_TYPE, id, null, null,
                    detail("username", before.username(), "mustChangePassword", true, "sessionsEnded", true));
            return find(id, false).orElseThrow().account();
        }));
    }

    @Override
    public ConsoleAccount deactivate(UUID id, CallerIdentity caller) {
        requireAdmin(caller, ACTION_DEACTIVATED, id);
        String[] username = new String[1];
        return write(username, () -> tx.execute(status -> {
            var before = lockedRow(id).account();
            username[0] = before.username();
            guardOwnAccount(before, caller, "deactivate");
            if (!before.active()) {
                return before;
            }
            if (before.isSuperAdmin()) {
                guardLastSuperAdmin(before, "deactivated");
            }
            var now = now();
            jdbc.update("""
                    UPDATE console_account SET active = false, tokens_valid_after = ?, updated_at = ?, updated_by = ?
                    WHERE id = ?
                    """, ts(now), ts(now), caller.subject(), id);
            audit.recordAllowed(caller, ACTION_DEACTIVATED, OBJECT_TYPE, id, null, null,
                    detail("username", before.username(), "sessionsEnded", true));
            return find(id, false).orElseThrow().account();
        }));
    }

    @Override
    public ConsoleAccount reactivate(UUID id, CallerIdentity caller) {
        requireAdmin(caller, ACTION_REACTIVATED, id);
        String[] username = new String[1];
        return write(username, () -> tx.execute(status -> {
            var before = lockedRow(id).account();
            username[0] = before.username();
            if (before.active()) {
                return before;
            }
            var now = now();
            // tokens_valid_after stays where deactivation put it: the sessions it ended stay ended.
            jdbc.update("""
                    UPDATE console_account SET active = true, failed_attempts = 0, locked_until = NULL,
                        updated_at = ?, updated_by = ?
                    WHERE id = ?
                    """, ts(now), caller.subject(), id);
            audit.recordAllowed(caller, ACTION_REACTIVATED, OBJECT_TYPE, id, null, null,
                    detail("username", before.username()));
            return find(id, false).orElseThrow().account();
        }));
    }

    @Override
    public ConsoleAccount unlock(UUID id, CallerIdentity caller) {
        requireAdmin(caller, ACTION_UNLOCKED, id);
        String[] username = new String[1];
        return write(username, () -> tx.execute(status -> {
            var current = lockedRow(id);
            var before = current.account();
            username[0] = before.username();
            var now = now();
            jdbc.update("""
                    UPDATE console_account SET failed_attempts = 0, locked_until = NULL, updated_at = ?, updated_by = ?
                    WHERE id = ?
                    """, ts(now), caller.subject(), id);
            audit.recordAllowed(caller, ACTION_UNLOCKED, OBJECT_TYPE, id, null, null,
                    detail("username", before.username(), "wasLockedUntil", before.lockedUntil(),
                            "failedAttempts", current.failedAttempts()));
            return find(id, false).orElseThrow().account();
        }));
    }

    // ── signing in ───────────────────────────────────────────────────────

    @Override
    public SignIn signInWithPassword(String username, String password, String remoteAddress) {
        var attempted = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        var given = password == null ? "" : password;
        if (!properties.enabled()) {
            refuse(null, attempted, "password", "disabled", remoteAddress, null);
            return refused();
        }
        var row = attempted.isEmpty() ? Optional.<Row>empty() : findByUsername(attempted);
        if (row.isEmpty()) {
            // Same work as a real check, so the time taken does not say whether the person exists.
            encoder.matches(given, dummyHash);
            refuse(null, attempted, "password", "unknown", remoteAddress, null);
            return refused();
        }
        var account = row.get().account();
        var hash = row.get().passwordHash();
        boolean matches = encoder.matches(given, hash == null ? dummyHash : hash) && hash != null;
        var now = now();
        if (!account.active()) {
            // Not counted: an inactive account cannot be locked into anything worse, and nothing about it changes.
            refuse(account, attempted, "password", "inactive", remoteAddress, null);
            return refused();
        }
        if (account.lockedUntil() != null && account.lockedUntil().isAfter(now)) {
            refuse(account, attempted, "password", "locked", remoteAddress, null);
            return new SignIn(Outcome.LOCKED, Optional.empty(), account.lockedUntil());
        }
        if (!matches) {
            var lockedUntil = countFailure(account.id(), now);
            validity.remove(account.username());
            refuse(account, attempted, "password", "wrong_password", remoteAddress, lockedUntil);
            return lockedUntil == null ? refused() : new SignIn(Outcome.LOCKED, Optional.empty(), lockedUntil);
        }
        return signedIn(account, "password", remoteAddress, now);
    }

    @Override
    public SignIn signInWithGoogle(String verifiedEmail, String remoteAddress) {
        var email = verifiedEmail == null ? "" : verifiedEmail.trim().toLowerCase(Locale.ROOT);
        if (!properties.googleEnabled()) {
            refuseGoogle(null, email, "disabled", remoteAddress);
            return refused();
        }
        var row = email.isEmpty() ? Optional.<Row>empty() : findByEmail(email);
        if (row.isEmpty()) {
            refuseGoogle(null, email, "unknown", remoteAddress);
            return refused();
        }
        var account = row.get().account();
        if (!account.active()) {
            refuseGoogle(account, email, "inactive", remoteAddress);
            return refused();
        }
        if (!account.googleAllowed()) {
            refuseGoogle(account, email, "google_not_allowed", remoteAddress);
            return refused();
        }
        // A password lock is not consulted: it guards against guessing a password, and a verified Google
        // ID token is not a guess. The person locked out of one door may still use the other.
        return signedIn(account, "google", remoteAddress, now());
    }

    @Override
    public ConsoleAccount changeOwnPassword(String username, String currentPassword, String newPassword) {
        var name = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        var row = name.isEmpty() ? Optional.<Row>empty() : findByUsername(name);
        if (row.isEmpty() || !row.get().account().active()) {
            throw new NotAuthorizedException("This account cannot change its password.");
        }
        var account = row.get().account();
        var self = personFor(account, name);
        var hash = row.get().passwordHash();
        if (hash == null) {
            throw new IllegalArgumentException("currentPassword: this account signs in with Google and has no password.");
        }
        var now = now();
        if (account.lockedUntil() != null && account.lockedUntil().isAfter(now)) {
            audit.recordDenied(self, ACTION_PASSWORD_CHANGED, OBJECT_TYPE, account.id(), null, null,
                    detail("username", name, "reason", "locked"));
            throw new NotAuthorizedException("This account is locked; try later.");
        }
        if (currentPassword == null || !encoder.matches(currentPassword, hash)) {
            // Counted like a failed sign-in: a stolen bearer must not become a way to guess the password.
            var lockedUntil = countFailure(account.id(), now);
            validity.remove(name);
            audit.recordDenied(self, ACTION_PASSWORD_CHANGED, OBJECT_TYPE, account.id(), null, null,
                    detail("username", name, "reason", "wrong_password", "lockedUntil", lockedUntil));
            throw new IllegalArgumentException("currentPassword: not the current password.");
        }
        checkPolicy("newPassword", newPassword, name);
        if (encoder.matches(newPassword, hash)) {
            throw new IllegalArgumentException("newPassword: must differ from the current password.");
        }
        var newHash = encoder.encode(newPassword);
        String[] key = {name};
        return write(key, () -> tx.execute(status -> {
            var at = now();
            // Ends the person's other sessions; the controller hands this one a fresh token minted after now.
            jdbc.update("""
                    UPDATE console_account SET password_hash = ?, must_change_password = false, password_changed_at = ?,
                        failed_attempts = 0, locked_until = NULL, tokens_valid_after = ?, updated_at = ?, updated_by = ?
                    WHERE id = ?
                    """, newHash, ts(at), ts(at), ts(at), name, account.id());
            audit.recordAllowed(self, ACTION_PASSWORD_CHANGED, OBJECT_TYPE, account.id(), null, null,
                    detail("username", name, "sessionsEnded", true));
            return find(account.id(), false).orElseThrow().account();
        }));
    }

    @Override
    public boolean tokenStillValid(String username, Instant issuedAt) {
        if (username == null || issuedAt == null) {
            return false;
        }
        var key = username.trim().toLowerCase(Locale.ROOT);
        var now = clock.instant();
        var cached = validity.get(key);
        if (cached == null || !cached.expiresAt().isAfter(now)) {
            var row = jdbc.query("SELECT active, tokens_valid_after FROM console_account WHERE username = ?",
                    (rs, i) -> new CachedValidity(rs.getBoolean("active"),
                            rs.getTimestamp("tokens_valid_after").toInstant(), now.plus(VALIDITY_CACHE_TTL)), key);
            cached = row.isEmpty() ? new CachedValidity(false, Instant.MAX, now.plus(VALIDITY_CACHE_TTL)) : row.getFirst();
            validity.put(key, cached);
        }
        // Exact, never truncated. A JWT's iat is whole seconds, so truncating the cutoff kept every token
        // minted in the same second as a reset or deactivation — one minted a moment before it, by whoever
        // held the old password, survived it for its whole life (security review, 11 October). The token
        // EdrakQi issues right after a change still works: HmacConsoleTokenIssuer rounds its iat up past
        // tokensValidAfter.
        return cached.active() && !issuedAt.isBefore(cached.tokensValidAfter());
    }

    // ── sign-in helpers ──────────────────────────────────────────────────

    private SignIn signedIn(ConsoleAccount account, String method, String remoteAddress, Instant now) {
        var updated = write(new String[] {account.username()}, () -> tx.execute(status -> {
            jdbc.update("""
                    UPDATE console_account SET failed_attempts = 0, locked_until = NULL, last_sign_in_at = ?,
                        last_sign_in_method = ?
                    WHERE id = ?
                    """, ts(now), method, account.id());
            audit.recordAllowed(personFor(account, account.username()), ACTION_SIGNED_IN, OBJECT_TYPE, account.id(),
                    null, null, detail("method", method, "remoteAddress", remoteAddress));
            return find(account.id(), false).orElseThrow().account();
        }));
        return new SignIn(Outcome.SIGNED_IN, Optional.of(updated), null);
    }

    /**
     * Counts one failure in a single statement, so two wrong guesses at once both count. A lock that has
     * already run out starts the count again rather than re-locking on the very next mistake.
     *
     * @return the instant the account is now locked until, or null if this failure did not lock it
     */
    private Instant countFailure(UUID id, Instant now) {
        var lockUntil = now.plus(Duration.ofMinutes(properties.lockMinutesOrDefault()));
        var rows = jdbc.query("""
                        UPDATE console_account SET
                            failed_attempts = CASE WHEN locked_until IS NOT NULL AND locked_until <= ? THEN 1
                                                   ELSE failed_attempts + 1 END,
                            locked_until = CASE
                                WHEN (CASE WHEN locked_until IS NOT NULL AND locked_until <= ? THEN 1
                                           ELSE failed_attempts + 1 END) >= ? THEN ?
                                WHEN locked_until IS NOT NULL AND locked_until <= ? THEN NULL
                                ELSE locked_until END
                        WHERE id = ?
                        RETURNING locked_until
                        """,
                (rs, i) -> instant(rs, "locked_until"),
                ts(now), ts(now), properties.maxFailedAttemptsOrDefault(), ts(lockUntil), ts(now), id);
        return rows.isEmpty() || rows.getFirst() == null || !rows.getFirst().isAfter(now) ? null : rows.getFirst();
    }

    private void refuse(ConsoleAccount account, String attempted, String method, String reason, String remoteAddress,
                        Instant lockedUntil) {
        var detail = detail("method", method, "reason", reason, "remoteAddress", remoteAddress,
                "lockedUntil", lockedUntil);
        if (account == null) {
            // ADR-051 §7: the attempted username in the detail, no object id.
            detail.put("attemptedUsername", attempted);
        }
        audit.recordDenied(personFor(account, attempted), ACTION_SIGN_IN_REFUSED, OBJECT_TYPE,
                account == null ? null : account.id(), null, null, detail);
    }

    private void refuseGoogle(ConsoleAccount account, String email, String reason, String remoteAddress) {
        var detail = detail("method", "google", "reason", reason, "remoteAddress", remoteAddress);
        if (account == null) {
            detail.put("attemptedEmail", email);
        }
        audit.recordDenied(personFor(account, null), ACTION_SIGN_IN_REFUSED, OBJECT_TYPE,
                account == null ? null : account.id(), null, null, detail);
    }

    /**
     * The audit trail's caller for a sign-in event. Nobody is identified yet, so the actor is the person the
     * attempt was for — or {@value #UNKNOWN_SUBJECT} when it matched nobody, never the attempted text as an
     * actor (an attacker should not be able to put arbitrary names in the actor column). No scopes: this
     * identity authorizes nothing, it only labels the record.
     */
    private static CallerIdentity personFor(ConsoleAccount account, String attempted) {
        if (account == null) {
            return new CallerIdentity(UNKNOWN_SUBJECT, ActorType.HUMAN, null, "UNKNOWN", Classification.PUBLIC, Set.of());
        }
        return new CallerIdentity(account.username(), ActorType.HUMAN, null, account.function(), account.clearance(),
                Set.of());
    }

    private static SignIn refused() {
        return new SignIn(Outcome.REFUSED, Optional.empty(), null);
    }

    // ── administration helpers ───────────────────────────────────────────

    private void requireAdmin(CallerIdentity caller, String action, UUID id) {
        if (caller == null) {
            throw new NotAuthorizedException("Managing console accounts requires edrak.admin.");
        }
        if (!caller.hasScope(SCOPE_ADMIN)) {
            audit.recordDenied(caller, action, OBJECT_TYPE, id, null, null,
                    detail("reason", "Managing console accounts requires edrak.admin."));
            throw new NotAuthorizedException("Managing console accounts requires edrak.admin.");
        }
    }

    private static void guardOwnAccount(ConsoleAccount target, CallerIdentity caller, String what) {
        if (target.username().equalsIgnoreCase(caller.subject())) {
            throw new ConsoleAccountConflictException("You cannot " + what + " your own account.");
        }
    }

    /**
     * Refuses when {@code target} is the only active super admin. The active super admins are locked
     * together, so two admins demoting each other at the same moment cannot both succeed and leave none.
     */
    private void guardLastSuperAdmin(ConsoleAccount target, String what) {
        var admins = jdbc.queryForList(
                "SELECT id FROM console_account WHERE active AND ? = ANY(scopes) ORDER BY id FOR UPDATE",
                UUID.class, SCOPE_ADMIN);
        if (admins.contains(target.id()) && admins.size() <= 1) {
            throw new ConsoleAccountConflictException(
                    "The last active super admin cannot be " + what + "; make someone else a super admin first.");
        }
    }

    private static void requireSignInPossible(boolean hasPassword, boolean googleAllowed, String email) {
        if (!hasPassword && !(googleAllowed && email != null)) {
            throw new IllegalArgumentException(
                    "password: an account needs a password, or Google allowed with an email, to be able to sign in.");
        }
    }

    private static ConsoleAccountConflictException conflictFor(DuplicateKeyException e, String username, String email) {
        var message = String.valueOf(e.getMostSpecificCause().getMessage());
        if (message.contains("console_account_email")) {
            return new ConsoleAccountConflictException("email: " + email + " is already another account's.");
        }
        if (message.contains("console_account_username") || username != null) {
            return new ConsoleAccountConflictException("username: " + username + " is already taken.");
        }
        return new ConsoleAccountConflictException("This account conflicts with an existing one.");
    }

    /** Runs a write and then forgets the cached validity of the account it touched, after it has committed. */
    private <T> T write(String[] username, Supplier<T> work) {
        try {
            return work.get();
        } finally {
            if (username[0] != null) {
                validity.remove(username[0]);
            }
        }
    }

    // ── validation ───────────────────────────────────────────────────────

    private static String username(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("username: required.");
        }
        var value = raw.trim().toLowerCase(Locale.ROOT);
        if (!USERNAME.matcher(value).matches()) {
            throw new IllegalArgumentException(
                    "username: 3 to 64 characters, letters, digits and . _ @ + - only.");
        }
        return value;
    }

    private static String displayName(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("displayName: required.");
        }
        var value = raw.trim();
        if (value.length() > MAX_DISPLAY_NAME) {
            throw new IllegalArgumentException("displayName: at most " + MAX_DISPLAY_NAME + " characters.");
        }
        return value;
    }

    /** Null or blank means no Google address (on an update: remove it). */
    private static String email(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        var value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.length() > MAX_EMAIL || !EMAIL.matcher(value).matches()) {
            throw new IllegalArgumentException("email: not a valid email address.");
        }
        return value;
    }

    private static String function(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("function: required.");
        }
        var value = raw.trim().toUpperCase(Locale.ROOT);
        if (value.length() > MAX_FUNCTION) {
            throw new IllegalArgumentException("function: at most " + MAX_FUNCTION + " characters.");
        }
        return value;
    }

    private static Classification clearance(Classification clearance) {
        if (clearance == null) {
            throw new IllegalArgumentException("clearance: required.");
        }
        return clearance;
    }

    private static Set<String> scopes(Set<String> raw) {
        if (raw == null || raw.isEmpty()) {
            throw new IllegalArgumentException("scopes: at least one scope.");
        }
        var value = new TreeSet<String>();
        for (var scope : raw) {
            var s = scope == null ? "" : scope.trim();
            if (!GRANTABLE_SCOPES.contains(s)) {
                throw new IllegalArgumentException("scopes: '" + s + "' is not one of " + new TreeSet<>(GRANTABLE_SCOPES) + ".");
            }
            value.add(s);
        }
        return Set.copyOf(value);
    }

    /** ADR-051 §5: long enough, not the username, not one character repeated — and within what BCrypt reads. */
    private void checkPolicy(String field, String password, String username) {
        var min = properties.minPasswordLengthOrDefault();
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException(field + ": required.");
        }
        if (password.codePointCount(0, password.length()) < min) {
            throw new IllegalArgumentException(field + ": at least " + min + " characters.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new IllegalArgumentException(field + ": at most " + MAX_PASSWORD_BYTES + " bytes.");
        }
        if (password.trim().equalsIgnoreCase(username)) {
            throw new IllegalArgumentException(field + ": must not be the username.");
        }
        if (password.codePoints().distinct().count() == 1) {
            throw new IllegalArgumentException(field + ": must not be one character repeated.");
        }
    }

    // ── rows ─────────────────────────────────────────────────────────────

    private Row lockedRow(UUID id) {
        return find(id, true).orElseThrow(() -> new ConsoleAccountNotFoundException(id));
    }

    private Optional<Row> find(UUID id, boolean forUpdate) {
        return jdbc.query("SELECT " + COLUMNS + " FROM console_account WHERE id = ?" + (forUpdate ? " FOR UPDATE" : ""),
                this::mapRow, id).stream().findFirst();
    }

    private Optional<Row> findByUsername(String username) {
        return jdbc.query("SELECT " + COLUMNS + " FROM console_account WHERE username = ?", this::mapRow, username)
                .stream().findFirst();
    }

    private Optional<Row> findByEmail(String email) {
        return jdbc.query("SELECT " + COLUMNS + " FROM console_account WHERE email = ?", this::mapRow, email)
                .stream().findFirst();
    }

    private Row mapRow(ResultSet rs, int i) throws SQLException {
        var scopes = (String[]) rs.getArray("scopes").getArray();
        var hash = rs.getString("password_hash");
        var account = new ConsoleAccount(
                rs.getObject("id", UUID.class),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("email"),
                rs.getBoolean("google_allowed"),
                hash != null,
                rs.getBoolean("must_change_password"),
                rs.getString("function_code"),
                Classification.valueOf(rs.getString("clearance")),
                Set.copyOf(Arrays.asList(scopes)),
                rs.getBoolean("active"),
                instant(rs, "locked_until"),
                instant(rs, "tokens_valid_after"),
                instant(rs, "created_at"),
                rs.getString("created_by"),
                instant(rs, "last_sign_in_at"),
                rs.getString("last_sign_in_method"));
        return new Row(account, hash, rs.getInt("failed_attempts"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    /** Microseconds: what timestamptz keeps, so an instant read back equals the one written. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static Timestamp ts(Instant instant) {
        return Timestamp.from(instant);
    }

    /** An ordered audit detail without the null entries. Never given a password, a hash or a token. */
    private static Map<String, Object> detail(Object... keyValues) {
        var map = new LinkedHashMap<String, Object>();
        for (int k = 0; k < keyValues.length; k += 2) {
            var value = keyValues[k + 1];
            if (value != null) {
                map.put((String) keyValues[k], value instanceof Instant instant ? instant.toString() : value);
            }
        }
        return map;
    }
}
