package com.isc.edrak.session.continuity;

import java.util.Map;

/**
 * Continuity's question of whatever console holds a person's chats (ADR-091): the chat references a person's chats
 * are known by — a pain filed from one names its chat, origin CONVERSATION — and the relationship session each one
 * runs as. The core owns the question; the console answers it. Without a console, there are none.
 */
public interface PersonsChats {

    /**
     * Each of the person's chats, by its own reference, with its relationship's {@code SES-} (or null); none whose
     * relationship is a test run or was discarded.
     */
    Map<String, String> chatsOf(String sub);
}
