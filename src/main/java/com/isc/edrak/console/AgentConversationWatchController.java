package com.isc.edrak.console;

import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Watching the enterprise talk to EdrakQi.
 *
 * <p>The owner could read every word EdrakQi said to a person and not one
 * word it said to Labeeb. Sixty-seven conversations had happened — each one
 * opened by the agent's own credential, so belonging to nobody's list and
 * shown on no page.
 *
 * <p>Read and nothing else, deliberately. There is no way in from here to
 * speak, rename, close or delete, and that is not an omission to be filled
 * later: a person typing into an agent's conversation would be putting words
 * in the agent's mouth, and the transcript is evidence that an experience may
 * one day rest on. Watching leaves a mark of its own — every read is audited.
 */
@RestController
@RequestMapping("/api/v1/console/agent-conversations")
public class AgentConversationWatchController {

    private final ConsoleChatService chats;
    private final CallerIdentityResolver callerResolver;

    public AgentConversationWatchController(ConsoleChatService chats, CallerIdentityResolver callerResolver) {
        this.chats = chats;
        this.callerResolver = callerResolver;
    }

    /** Every conversation an agent has held with EdrakQi, newest first, without the words. */
    @GetMapping
    public List<ConsoleChatController.ChatResponse> all() {
        return chats.watchable(callerResolver.current()).stream()
                .map(s -> ConsoleChatController.ChatResponse.from(s, false, chats))
                .toList();
    }

    /** One of them, with the words. */
    @GetMapping("/{id}")
    public ConsoleChatController.ChatResponse one(@PathVariable String id) {
        return ConsoleChatController.ChatResponse.from(chats.watch(id, callerResolver.current()), true, chats);
    }
}
