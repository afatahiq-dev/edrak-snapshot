package com.isc.edrak.accounts;

import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Who may sign in to the console, and the rules for changing that (ADR-051).
 *
 * <p>The administration methods take the caller and refuse anyone without
 * {@link #SCOPE_ADMIN} ({@code NotAuthorizedException}, audited as DENIED).
 * Every change is audited as ALLOWED with object type {@link #OBJECT_TYPE}.
 * The sign-in methods are called before anyone is identified and audit their
 * own outcome.
 */
public interface ConsoleAccounts {

    /** The super admin's scope: grants console access, and nothing else. */
    String SCOPE_ADMIN = "edrak.admin";
    /** Every scope an account may hold. */
    Set<String> GRANTABLE_SCOPES = Set.of(CallerIdentity.SCOPE_READ, CallerIdentity.SCOPE_PROPOSE,
            CallerIdentity.SCOPE_VALIDATE, SCOPE_ADMIN);
    /** The {@code iss} of every token EdrakQi issues to a console account. */
    String ISSUER = "edrak-console";
    String OBJECT_TYPE = "CONSOLE_ACCOUNT";

    // audit actions
    String ACTION_CREATED = "CONSOLE_ACCOUNT_CREATED";
    String ACTION_UPDATED = "CONSOLE_ACCOUNT_UPDATED";
    String ACTION_PASSWORD_RESET = "CONSOLE_ACCOUNT_PASSWORD_RESET";
    String ACTION_PASSWORD_CHANGED = "CONSOLE_ACCOUNT_PASSWORD_CHANGED";
    String ACTION_DEACTIVATED = "CONSOLE_ACCOUNT_DEACTIVATED";
    String ACTION_REACTIVATED = "CONSOLE_ACCOUNT_REACTIVATED";
    String ACTION_UNLOCKED = "CONSOLE_ACCOUNT_UNLOCKED";
    String ACTION_SIGNED_IN = "CONSOLE_SIGNED_IN";
    String ACTION_SIGN_IN_REFUSED = "CONSOLE_SIGN_IN_REFUSED";

    /**
     * @param password initial password, or null for a Google-only account; when given, the person must change it at first sign-in
     */
    record NewAccount(String username, String displayName, String email, boolean googleAllowed, String password,
                      String function, Classification clearance, Set<String> scopes) {
    }

    /** Null fields are left as they are. A change of scopes, clearance or function ends open sessions. */
    record AccountChange(String displayName, String email, Boolean googleAllowed, String function,
                         Classification clearance, Set<String> scopes) {
    }

    /** How a sign-in attempt ended; {@code account} is present only on SIGNED_IN. Nothing else reaches the caller. */
    enum Outcome { SIGNED_IN, REFUSED, LOCKED }

    record SignIn(Outcome outcome, Optional<ConsoleAccount> account, Instant lockedUntil) {
    }

    // ── administration (edrak.admin) ─────────────────────────────────────

    List<ConsoleAccount> list(CallerIdentity caller);

    ConsoleAccount get(UUID id, CallerIdentity caller);

    ConsoleAccount create(NewAccount account, CallerIdentity caller);

    ConsoleAccount update(UUID id, AccountChange change, CallerIdentity caller);

    /** Sets a new password the person must change at next sign-in; ends open sessions; clears any lock. */
    ConsoleAccount resetPassword(UUID id, String newPassword, CallerIdentity caller);

    /** Ends open sessions. Refused for the caller's own account and for the last active super admin. */
    ConsoleAccount deactivate(UUID id, CallerIdentity caller);

    ConsoleAccount reactivate(UUID id, CallerIdentity caller);

    ConsoleAccount unlock(UUID id, CallerIdentity caller);

    // ── signing in (no caller yet) ───────────────────────────────────────

    /**
     * Checks a username and password. Unknown usernames take as long as known ones; failures count toward a
     * lock; a locked or inactive account is refused without saying which.
     */
    SignIn signInWithPassword(String username, String password, String remoteAddress);

    /** A Google sign-in whose ID token has already been verified: allowed only for an active account with this email and Google allowed. */
    SignIn signInWithGoogle(String verifiedEmail, String remoteAddress);

    /** The signed-in person changes their own password; ends their other sessions. */
    ConsoleAccount changeOwnPassword(String username, String currentPassword, String newPassword);

    /**
     * Whether a token this service's issuer minted is still good: the account exists, is active, and the
     * token was issued at or after {@code tokensValidAfter}. Called on every request bearing such a token,
     * so it must be cheap (a short cache is acceptable; a stale "valid" answer must not outlive 30 seconds).
     */
    boolean tokenStillValid(String username, Instant issuedAt);
}
