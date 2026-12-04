package com.isc.edrak.wire;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.SessionNotFoundException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

/**
 * The conversation between EdrakQi and the agents, readable.
 *
 * <p>The wire ({@link WireController}) answers "what went over which channel",
 * packet by packet. This answers the question the owner asked on 17 October
 * 2026 — why he could not see the conversation between EdrakQi and the agents
 * around it — by reading one session as a conversation: what the agent did,
 * what the person said, and what EdrakQi said and how it reached the agent
 * ({@link WireDialogue}).
 *
 * <p>Under the wire's rule, because it reads the same evidence and more: a
 * validator, or a person given the wire of named agents (ADR-092), who reads
 * those agents' conversations and no other; every read audited, and a read
 * that cannot be audited is not served. A conversation belongs to the agent
 * that holds its session, and one outside a holder's agents answers as an
 * unknown one does. An agent reads its own conversation through its own
 * credential ({@code edrak.session_events}), never through this. Reading only.
 */
@RestController
@RequestMapping({"/api/v1/wire", "/api/v1/console/wire"})
public class WireDialogueController {

    private final WireDialogue dialogue;
    private final AuditService audit;
    private final CallerIdentityResolver callerResolver;
    private final WireAccess access;

    public WireDialogueController(WireDialogue dialogue, AuditService audit, CallerIdentityResolver callerResolver,
                                  WireAccess access) {
        this.dialogue = dialogue;
        this.audit = audit;
        this.callerResolver = callerResolver;
        this.access = access;
    }

    /**
     * Every conversation EdrakQi holds with an agent, newest activity first,
     * and the agents they belong to — the agents that call EdrakQi, and those
     * EdrakQi calls out to over HTTP, whose side is on the wire alone. The
     * console's own chats with a person are marked, not hidden.
     *
     * @param agent only this agent's conversations
     * @param q     only the conversations holding these words: in the session's id, its purpose, who spoke, what was
     *              said, or what EdrakQi said into it
     */
    @GetMapping("/dialogues")
    public WireDialogue.WireConversationsRead conversations(@RequestParam(required = false) String agent,
                                                            @RequestParam(required = false) String q,
                                                            @RequestParam(defaultValue = "100") int limit) {
        var reader = WireController.reader(callerResolver, access);
        var read = dialogue.conversations(agent, q, limit, reader.reach());
        audit.recordRead(reader.caller(), "WIRE_READ", "MCP_EXCHANGE", null, null, null, reader.reach().detail(
                Map.of("conversations", read.conversations().size(), "agent", agent == null ? "" : agent,
                        "searched", q == null || q.isBlank() ? "" : q.strip())));
        return read;
    }

    /**
     * One conversation, as a conversation: oldest line first, a page at a
     * time going back from {@code before}.
     *
     * @param sessionRef the session's public id, SES-…
     * @param before     read what was said before this instant (the previous page's {@code older})
     * @param limit      at most this many items from each source — wire rows, events, turns
     */
    @GetMapping("/sessions/{sessionRef}/dialogue")
    public WireDialogue.WireDialogueRead dialogue(@PathVariable String sessionRef,
                                                  @RequestParam(required = false) String before,
                                                  @RequestParam(defaultValue = "300") int limit) {
        var reader = WireController.reader(callerResolver, access);
        var session = sessionRef == null ? "" : sessionRef.trim();
        if (session.isEmpty() || session.length() > 32) {
            throw new IllegalArgumentException("A conversation is named by its session's public id, "
                    + "such as SES-00000581.");
        }
        // Whose conversation it is, before a word of it is read: the agent
        // holding the session. Outside a holder's agents it is not found, as
        // a session that does not exist is not, so the answer names nothing.
        if (!reader.reach().everything() && !reader.reach().holds(dialogue.agentOf(session))) {
            throw new SessionNotFoundException(session);
        }
        var read = dialogue.read(session, before == null || before.isBlank() ? null : Instant.parse(before.trim()),
                limit);
        audit.recordRead(reader.caller(), "WIRE_READ", "MCP_EXCHANGE", null, session, null,
                reader.reach().detail(Map.of("dialogue", session, "lines", read.lines().size())));
        return read;
    }
}
