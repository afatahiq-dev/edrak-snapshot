package com.isc.edrak.console;

import com.isc.edrak.security.CallerIdentityResolver;
import tools.jackson.databind.ObjectMapper;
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

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The console chat's routes.
 *
 * <p>Opening a chat needs the validate scope, because it issues an agent key
 * and that is the rule for issuing one. Talking in it needs only the read
 * scope: the person is reading what the agent finds; whatever gets written is
 * written by the agent under its own key, through {@code /mcp}, under the
 * same rules as any agent.
 *
 * <p>A message is answered as a stream of server-sent events, one per thing
 * that happened — text as it arrives, each tool call with its input, each
 * result as the model saw it — so the person watches the agent work rather
 * than waiting for a summary of it.
 */
@RestController
@RequestMapping("/api/v1/console/chats")
public class ConsoleChatController {

    private static final Logger log = LoggerFactory.getLogger(ConsoleChatController.class);

    private final ConsoleChatService chats;
    private final CallerIdentityResolver callerResolver;
    private final ObjectMapper json;
    private final ExecutorService turns = Executors.newVirtualThreadPerTaskExecutor();

    public ConsoleChatController(ConsoleChatService chats, CallerIdentityResolver callerResolver,
                                 ObjectMapper json) {
        this.chats = chats;
        this.callerResolver = callerResolver;
        this.json = json;
    }

    public record OpenRequest(String purpose) {
    }

    /** @param source optional public id of a source whose fragments accompany the message as document context */
    /** @param language the console's language for this turn ("ar" | "en"); optional */
    public record MessageRequest(@NotBlank String text, String source, String language) {
    }

    public record ChatResponse(String id, String openedBy, String function, String agentSubject,
                               String agentKey, String relationshipSession, String purpose, String openedAt, boolean busy, boolean closed,
                               int statements, long inputTokens, long outputTokens, long cacheReadTokens,
                               List<ConsoleChatSession.Turn> transcript,
                               List<ConsoleChatSession.Produced> produced,
                               List<java.util.Map<String, Object>> replay,
                               String counterpart, String counterpartAgentId, ConsoleChatService.Usage usage,
                               List<ReadBy> readBy) {
        static ChatResponse from(ConsoleChatSession s, boolean withTranscript, ConsoleChatService chats) {
            return from(s, withTranscript, chats, null);
        }

        /** @param readings who read it through the people-conversations surface, shown to its owner; null elsewhere */
        static ChatResponse from(ConsoleChatSession s, boolean withTranscript, ConsoleChatService chats,
                                 List<ConsoleChatStore.Reading> readings) {
            return new ChatResponse(s.getId(), s.getOpenedBy(), s.getFunction(), s.getAgentSubject(),
                    s.getAgentKeyPublicId(), s.getRelationshipSessionId(), s.getPurpose(), s.getOpenedAt().toString(), s.isBusy(), s.isClosed(),
                    s.getStatements(), s.getInputTokens(), s.getOutputTokens(), s.getCacheReadTokens(),
                    withTranscript ? s.transcript() : null,
                    s.produced(),
                    withTranscript ? chats.replay(s) : null,
                    s.getCounterpart(), s.getCounterpartAgentId(), chats.usage(s),
                    readings == null ? null : readings.stream().map(ReadBy::from).toList());
        }
    }

    /**
     * Somebody who read this conversation although it is not theirs: a
     * validator cleared for RESTRICTED (ADR-049 amendment 1). The owner is
     * shown every one, newest first, from the audit.
     */
    public record ReadBy(String reader, String readerFunction, String at) {
        static ReadBy from(ConsoleChatStore.Reading r) {
            return new ReadBy(r.reader(), r.readerFunction(), r.at().toString());
        }
    }

    @GetMapping("/status")
    public ConsoleChatService.Status status() {
        return chats.status();
    }

    /** Consumption per model across every conversation on this instance. */
    @GetMapping("/usage")
    public List<ConsoleChatStore.ModelUsage> usage() {
        callerResolver.current();
        return chats.usageByModel();
    }

    @GetMapping
    public List<ChatResponse> mine() {
        var mine = chats.mine(callerResolver.current());
        var readings = chats.readings(mine.stream().map(ConsoleChatSession::getId).toList());
        return mine.stream().map(s -> ChatResponse.from(s, false, chats, readings.getOrDefault(s.getId(), List.of()))).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ChatResponse open(@RequestBody(required = false) OpenRequest request) {
        return ChatResponse.from(chats.open(request == null ? null : request.purpose(),
                callerResolver.current()), true, chats);
    }

    @GetMapping("/{id}")
    public ChatResponse get(@PathVariable String id) {
        var chat = chats.get(id, callerResolver.current());
        return ChatResponse.from(chat, true, chats, chats.readings(List.of(chat.getId())).getOrDefault(chat.getId(), List.of()));
    }

    public record RenameRequest(String purpose) {
    }

    @org.springframework.web.bind.annotation.PutMapping("/{id}")
    public ChatResponse rename(@PathVariable String id, @RequestBody RenameRequest request) {
        return ChatResponse.from(chats.rename(id, request == null ? null : request.purpose(), callerResolver.current()), false, chats);
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        chats.delete(id, callerResolver.current());
    }

    @PostMapping("/{id}/close")
    public ChatResponse close(@PathVariable String id) {
        return ChatResponse.from(chats.close(id, callerResolver.current()), true, chats);
    }

    public record BeginRequest(String language) {
    }

    /** EdrakQi speaks first: the opening turn, streamed like any other. */
    @PostMapping(value = "/{id}/begin", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter begin(@PathVariable String id, @RequestBody(required = false) BeginRequest request) {
        var caller = callerResolver.current();
        chats.resume(id, caller); // on the request thread: the credential exchange needs the person's bearer
        var emitter = new SseEmitter(0L);
        turns.submit(() -> {
            try {
                chats.begin(id, request == null ? null : request.language(), caller, event -> {
                    try {
                        emitter.send(SseEmitter.event().name(event.type())
                                .data(json.writeValueAsString(event.data()), MediaType.APPLICATION_JSON));
                    } catch (IOException | IllegalStateException gone) {
                        log.debug("Console chat {}: client gone mid-opening", id);
                    }
                });
                emitter.complete();
            } catch (RuntimeException failure) {
                try {
                    emitter.send(SseEmitter.event().name("error")
                            .data(json.writeValueAsString(java.util.Map.of("message", String.valueOf(failure.getMessage()))), MediaType.APPLICATION_JSON));
                } catch (IOException | IllegalStateException ignored) {
                    // nothing left to tell
                }
                emitter.complete();
            }
        });
        return emitter;
    }

    @PostMapping(value = "/{id}/messages", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter send(@PathVariable String id, @Valid @RequestBody MessageRequest request) {
        var caller = callerResolver.current();
        // Resolve ownership on the request thread, so a bad id is a 404 and not
        // an event on a stream that had to be opened first.
        chats.resume(id, caller); // on the request thread: the credential exchange needs the person's bearer
        var emitter = new SseEmitter(0L);
        turns.submit(() -> {
            try {
                chats.send(id, request.text(), request.source(), null, request.language(), caller, event -> {
                    try {
                        emitter.send(SseEmitter.event().name(event.type())
                                .data(json.writeValueAsString(event.data()), MediaType.APPLICATION_JSON));
                    } catch (IOException | IllegalStateException gone) {
                        // The browser went away; the turn finishes for the
                        // history's sake, silently.
                        log.debug("Console chat {}: client gone mid-turn", id);
                    }
                });
                emitter.complete();
            } catch (RuntimeException failure) {
                try {
                    emitter.send(SseEmitter.event().name("error")
                            .data(json.writeValueAsString(java.util.Map.of("message",
                                    String.valueOf(failure.getMessage()))), MediaType.APPLICATION_JSON));
                } catch (IOException | IllegalStateException ignored) {
                    // nothing left to tell
                }
                emitter.complete();
            }
        });
        return emitter;
    }
}
