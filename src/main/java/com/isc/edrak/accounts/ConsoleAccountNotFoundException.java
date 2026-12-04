package com.isc.edrak.accounts;

import java.util.UUID;

/** No console account with this id: {@code 404}. */
public class ConsoleAccountNotFoundException extends RuntimeException {
    public ConsoleAccountNotFoundException(UUID id) {
        super("No console account " + id + ".");
    }
}
