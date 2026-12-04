package com.isc.edrak.console.model;

import com.anthropic.models.messages.Message;

/** The words of an assistant turn, whatever blocks it came in. */
final class ConversationModelText {

    private ConversationModelText() {
    }

    static String of(Message message) {
        var sb = new StringBuilder();
        message.content().forEach(block -> block.text().ifPresent(t -> sb.append(t.text())));
        return sb.toString();
    }
}
