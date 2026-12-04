package com.isc.edrak.console;

/**
 * The reader asked to read, as somebody else's, a conversation that is their
 * own. Refused with a pointer to the ordinary route, so a person is never
 * recorded as having read themselves (ADR-049 amendment 1).
 */
public class PersonConversationIsYoursException extends RuntimeException {

    private final String id;

    public PersonConversationIsYoursException(String id) {
        super("Chat %s is your own. Open it at /api/v1/console/chats/%s; this surface is for reading other people's."
                .formatted(id, id));
        this.id = id;
    }

    public String id() {
        return id;
    }
}
