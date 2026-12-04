package com.isc.edrak.console;

import com.isc.edrak.wire.WireDialogue;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * The tools EdrakQi called in its own chats, for the Agent conversations page.
 *
 * <p>The page read a console or agent chat's relationship session and showed
 * the turns; what EdrakQi looked up and did in between — its in-process tools,
 * which never cross the wire — was only in the chat's own record. This hands
 * that record to {@link WireDialogue}, which serves it under the wire's rule
 * (a validator only, every read audited). Lazily, because the chat service
 * reaches far and the wire is built early.
 */
@Component
class ConsoleChatLookups implements WireDialogue.ChatLookups {

    private final ObjectProvider<ConsoleChatService> chats;

    ConsoleChatLookups(ObjectProvider<ConsoleChatService> chats) {
        this.chats = chats;
    }

    @Override
    public List<WireDialogue.Looked> lookups(String sessionPublicId) {
        var service = chats.getIfAvailable();
        return service == null ? List.of() : service.lookups(sessionPublicId);
    }
}
