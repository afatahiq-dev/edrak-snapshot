package com.isc.edrak.accounts;

/**
 * The change would break a rule about who exists or who can still administer:
 * a username or email already taken, the last active super admin, or the
 * caller's own account. {@code 409}. Invalid input is {@code IllegalArgumentException} ({@code 400}).
 */
public class ConsoleAccountConflictException extends RuntimeException {
    public ConsoleAccountConflictException(String message) {
        super(message);
    }
}
