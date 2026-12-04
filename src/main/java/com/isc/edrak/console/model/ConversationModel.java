package com.isc.edrak.console.model;

import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageParam;
import com.anthropic.models.messages.Tool;
import com.isc.edrak.console.ConsoleChatService.ChatEvent;

import java.util.List;
import java.util.function.Consumer;

/**
 * The model behind a conversation — a port, so the LLM is a configuration,
 * not a dependency. The transcript's canonical shape is the Anthropic
 * message format (it is what the record stores and replays); an adapter for
 * another provider translates to its wire and back, and returns the
 * assistant turn in that same shape. Switching providers therefore never
 * touches a stored conversation, the context budget, the fold or the replay.
 *
 * <p>Cognition is not here: this is the conversational surface's model
 * (ADR-035 channel 1). Perception stays sovereign and frozen (A1/A3).
 */
public interface ConversationModel {

    /** The provider's short name — anthropic, openai — and the model id it will answer with. */
    String provider();

    String modelName();

    /** Whether a credential is present for this provider; without one the chat refuses to open. */
    boolean configured();

    /**
     * One completion. The system text and tools are the stable prefix; the
     * history is the conversation so far in the canonical shape. Text and
     * thinking deltas are emitted as they stream; the returned message is
     * appended to the history by the caller.
     */
    Message complete(Request request, Consumer<ChatEvent> emit);

    /**
     * Whether the usage on a returned message is the provider's own count.
     * A provider that counts nothing back has its usage estimated by EdrakQi
     * instead, and every place the numbers are shown says so: an estimate is
     * never presented as a measurement.
     */
    default boolean countsItsOwnTokens() {
        return true;
    }

    /**
     * @param system      the instruction (cached where the provider caches)
     * @param history     the conversation so far
     * @param tools       the tools the model may call, in the canonical shape (may be empty)
     * @param maxTokens   the output ceiling
     * @param effort      low / medium / high / xhigh / max, mapped by each adapter to what it has
     * @param thinking    whether the model may reason before answering (summarised when it streams)
     */
    record Request(String system, List<MessageParam> history, List<Tool> tools, long maxTokens, String effort, boolean thinking) {
    }
}
