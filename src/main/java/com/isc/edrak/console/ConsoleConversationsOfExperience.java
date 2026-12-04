package com.isc.edrak.console;

import com.isc.edrak.review.ConversationsOfExperience;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/** The review's question about conversations, answered from the console's own store. */
@Component
class ConsoleConversationsOfExperience implements ConversationsOfExperience {

    private final ConsoleChatStore chats;

    ConsoleConversationsOfExperience(ConsoleChatStore chats) {
        this.chats = chats;
    }

    @Override
    public List<Conversation> producing(String publicId) {
        return chats.producing(publicId).stream()
                .map(r -> new Conversation(text(r.get("id")), text(r.get("purpose")), text(r.get("opened_by")),
                        text(r.get("counterpart")), text(r.get("opened_at"))))
                .toList();
    }

    @Override
    public Map<String, Object> latestRevealFor(String publicId) {
        return chats.latestRevealFor(publicId);
    }

    @Override
    public List<UnrecordedReveal> unrecordedReveals(String openedBy) {
        return chats.unrecordedReveals(openedBy).stream()
                .map(r -> new UnrecordedReveal(r.id(), r.openedBy(), r.purpose(), r.counterpart(), r.openedAt(), r.reveal()))
                .toList();
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
