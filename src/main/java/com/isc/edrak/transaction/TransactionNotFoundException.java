package com.isc.edrak.transaction;

/**
 * No transaction pattern or service by that reference, or none the caller is
 * cleared to read. Answered alike (404), so a refusal does not confirm that a
 * classified one exists.
 */
public class TransactionNotFoundException extends RuntimeException {

    public TransactionNotFoundException(String reference) {
        super("No transaction pattern or service for reference '%s'.".formatted(reference));
    }

    public TransactionNotFoundException(String reference, long version) {
        super("No version %d of '%s'.".formatted(version, reference));
    }
}
