package com.isc.edrak.console;

import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Reading people's conversations with EdrakQi, as a validator cleared for
 * RESTRICTED (ADR-049 amendment 1, the owner's decision of 10 October 2026).
 *
 * <p>A person's chat was readable by that person and nobody else, with no
 * validator override. The owner decided that a validator holding RESTRICTED
 * clearance may open any person's chat, read-only, on two conditions: every
 * reading is written to the audit naming who read whose conversation, and the
 * person's own chat shows that it was read and by whom.
 *
 * <p>Read and nothing else. There is no verb here but GET: speaking,
 * renaming, closing and deleting stay the owner's, on the owner's routes,
 * which still refuse everyone else. An agent never reads here, whatever it
 * holds.
 */
@RestController
@RequestMapping("/api/v1/console/people-conversations")
public class PeopleConversationsController {

    private final ConsoleChatService chats;
    private final CallerIdentityResolver callerResolver;

    public PeopleConversationsController(ConsoleChatService chats, CallerIdentityResolver callerResolver) {
        this.chats = chats;
        this.callerResolver = callerResolver;
    }

    /** One person's conversation as listed: whose, what for, when, how far it got, what it produced. No words. */
    public record PersonConversationResponse(String id, String owner, String ownerFunction, String purpose,
                                             String openedAt, String closedAt, String state, int statements,
                                             String model, List<String> producedIds) {
        static PersonConversationResponse from(ConsoleChatStore.PersonConversation c) {
            return new PersonConversationResponse(c.id(), c.owner(), c.ownerFunction(), c.purpose(),
                    c.openedAt().toString(), c.closedAt() == null ? null : c.closedAt().toString(),
                    c.closed() ? "CLOSED" : "OPEN", c.statements(), c.model(), c.producedIds());
        }
    }

    /** Every person's conversation, most recently active first. Audited once per call. */
    @GetMapping
    public List<PersonConversationResponse> all() {
        return chats.peopleConversations(callerResolver.current()).stream()
                .map(PersonConversationResponse::from)
                .toList();
    }

    /** One of them, whole: transcript and replay. Audited before it is served; the owner is shown the reading. */
    @GetMapping("/{id}")
    public ConsoleChatController.ChatResponse one(@PathVariable String id) {
        return ConsoleChatController.ChatResponse.from(chats.readPersonConversation(id, callerResolver.current()), true, chats);
    }
}
