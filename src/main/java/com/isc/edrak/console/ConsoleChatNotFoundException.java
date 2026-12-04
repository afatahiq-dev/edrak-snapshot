package com.isc.edrak.console;

/** No open chat with that id for this caller — the same answer whether it never existed or is someone else's. */
public class ConsoleChatNotFoundException extends RuntimeException {
    public ConsoleChatNotFoundException(String id) {
        super("No chat %s.".formatted(id));
    }
}
