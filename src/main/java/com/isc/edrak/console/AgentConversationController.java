package com.isc.edrak.console;

import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.wire.HeardStream;
import com.isc.edrak.wire.WireTap;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The conversation EdrakQi leads with an agent — the same one it leads with a
 * person at the console, over HTTP + SSE, for Labeeb and the agents ISC lives
 * among (ELCP-001 §5). EdrakQi opens; the agent answers, relaying people's
 * words verbatim when it has them; EdrakQi grounds, reveals, proposes and
 * demands. The agent's own bearer is the conversation's credential.
 */
@RestController
@RequestMapping("/api/v1/agent-chats")
public class AgentConversationController {

    private static final Logger log = LoggerFactory.getLogger(AgentConversationController.class);

    private final ConsoleChatService chats;
    private final CallerIdentityResolver callerResolver;
    private final ObjectMapper json;
    private final ExecutorService turns = Executors.newVirtualThreadPerTaskExecutor();
    private final org.springframework.beans.factory.ObjectProvider<WireTap> wire;

    public AgentConversationController(ConsoleChatService chats, CallerIdentityResolver callerResolver, ObjectMapper json,
                                       org.springframework.beans.factory.ObjectProvider<WireTap> wire) {
        this.wire = wire;
        this.chats = chats;
        this.callerResolver = callerResolver;
        this.json = json;
    }

    public record OpenRequest(String purpose) {
    }

    public record BeginRequest(String language) {
    }

    /**
     * @param text          what the agent says
     * @param relayFunction when the text is a person's words relayed verbatim: the function that spoke them
     *                      (e.g. MERCHANT_OPERATIONS). Omit when the agent speaks for itself.
     */
    public record MessageRequest(@NotBlank String text, String relayFunction, String language) {
    }

    /** Whether EdrakQi is there to talk, and with which model — the same answer the console gets. */
    @GetMapping("/status")
    public ConsoleChatService.Status status() {
        callerResolver.current();
        return chats.status();
    }

    @GetMapping
    public List<ConsoleChatController.ChatResponse> mine() {
        return chats.mine(callerResolver.current()).stream().map(s -> ConsoleChatController.ChatResponse.from(s, false, chats)).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ConsoleChatController.ChatResponse open(@RequestBody(required = false) OpenRequest request) {
        return ConsoleChatController.ChatResponse.from(
                chats.openForAgent(request == null ? null : request.purpose(), callerResolver.current()), true, chats);
    }

    @GetMapping("/{id}")
    public ConsoleChatController.ChatResponse get(@PathVariable String id) {
        return ConsoleChatController.ChatResponse.from(chats.get(id, callerResolver.current()), true, chats);
    }

    @org.springframework.web.bind.annotation.PutMapping("/{id}")
    public ConsoleChatController.ChatResponse rename(@PathVariable String id, @RequestBody ConsoleChatController.RenameRequest request) {
        return ConsoleChatController.ChatResponse.from(chats.rename(id, request == null ? null : request.purpose(), callerResolver.current()), false, chats);
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        chats.delete(id, callerResolver.current());
    }

    @PostMapping("/{id}/close")
    public ConsoleChatController.ChatResponse close(@PathVariable String id) {
        return ConsoleChatController.ChatResponse.from(chats.close(id, callerResolver.current()), true, chats);
    }

    /** EdrakQi speaks first. */
    @PostMapping(value = "/{id}/begin", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter begin(@PathVariable String id, @RequestBody(required = false) BeginRequest request) {
        var caller = callerResolver.current();
        var chat = chats.resume(id, caller); // on the request thread: the agent's bearer lives here
        return stream(id, heard(BEGIN_ROUTE, caller, chat),
                emit -> chats.begin(id, request == null ? null : request.language(), caller, emit));
    }

    @PostMapping(value = "/{id}/messages", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter send(@PathVariable String id, @Valid @RequestBody MessageRequest request) {
        var caller = callerResolver.current();
        var chat = chats.resume(id, caller);
        return stream(id, heard(MESSAGES_ROUTE, caller, chat),
                emit -> chats.send(id, request.text(), null, request.relayFunction(), request.language(), caller, emit));
    }

    static final String BEGIN_ROUTE = "POST /api/v1/agent-chats/{id}/begin";
    static final String MESSAGES_ROUTE = "POST /api/v1/agent-chats/{id}/messages";

    /**
     * The turn's stream as the wire hears it (ADR-073): EdrakQi speaking to an
     * agent is the conversation the owner asked to see. The chat is named in
     * the opening; the relationship session it syncs into, when it has one, is
     * the row's session.
     */
    private HeardStream heard(String route, CallerIdentity caller, ConsoleChatSession chat) {
        return HeardStream.of(wire.getIfAvailable(), WireTap.Channel.SSE, route, caller,
                chat == null ? null : chat.getRelationshipSessionId(), null);
    }

    private SseEmitter stream(String id, HeardStream heard,
                              java.util.function.Consumer<java.util.function.Consumer<ConsoleChatService.ChatEvent>> turn) {
        var emitter = new SseEmitter(0L);
        heard.opened(emitter, Map.of("chat", id));
        var frame = new java.util.concurrent.atomic.AtomicLong();
        turns.submit(() -> {
            try {
                turn.accept(event -> {
                    var n = frame.incrementAndGet();
                    String data = null;
                    var began = System.nanoTime();
                    try {
                        data = json.writeValueAsString(event.data());
                        emitter.send(SseEmitter.event().name(event.type()).data(data, MediaType.APPLICATION_JSON));
                        if ("delta".equals(event.type())) {
                            // A model's text arrives in hundreds of pieces and then whole, as "text": the
                            // whole is recorded, the pieces counted.
                            heard.fragment();
                        } else {
                            heard.sent(event.type(), event.type(), n, event.type(), data, false,
                                    com.isc.edrak.session.delivery.SseSink.since(began));
                        }
                    } catch (IOException | IllegalStateException gone) {
                        log.debug("Agent conversation {}: client gone mid-turn", id);
                        heard.failed(event.type(), event.type(), n, event.type(), data, false, gone,
                                com.isc.edrak.session.delivery.SseSink.since(began));
                        heard.closed("CLIENT_GONE", gone.getMessage());
                    }
                });
                emitter.complete();
            } catch (RuntimeException failure) {
                try {
                    var data = json.writeValueAsString(Map.of("message", String.valueOf(failure.getMessage())));
                    emitter.send(SseEmitter.event().name("error").data(data, MediaType.APPLICATION_JSON));
                    heard.sent("error", "error", frame.incrementAndGet(), "error", data, false, 0L);
                } catch (IOException | IllegalStateException ignored) {
                    // nothing left to tell
                }
                emitter.complete();
            }
        });
        return emitter;
    }
}
