package com.isc.edrak.mcp;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.session.SessionState;
import com.isc.edrak.session.SessionStateRefusal;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.spec.McpError;
import org.springframework.ai.mcp.annotation.context.DefaultMcpSyncRequestContext;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;
import org.springframework.ai.mcp.annotation.method.tool.AbstractMcpToolMethodCallback;
import org.springframework.ai.mcp.annotation.method.tool.AbstractSyncMcpToolMethodCallback;
import org.springframework.ai.mcp.annotation.method.tool.ReturnMode;
import org.springframework.ai.mcp.annotation.method.tool.SyncMcpToolMethodCallback;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Method;
import java.lang.reflect.UndeclaredThrowableException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BiFunction;

/**
 * A refusal reaches an agent with its code (EOC-001 art. 13; BAIP-001 §16).
 *
 * <p>Spring AI renders a tool's exception as its message and nothing else
 * ({@code AbstractSyncMcpToolMethodCallback#createSyncErrorResult}), so a
 * {@link RefusedException} reached the agent as a sentence: the REST answer
 * carried {@code code} and {@code remedy}, the MCP answer did not, and an agent
 * had nothing stable to branch on (Nawaar, 21–22 October 2026). Here the
 * callback Spring AI built for each {@code @McpTool} method is rebuilt as one
 * that renders a refusal as a single JSON text block —
 * {@code {"code":…,"message":…,"remedy":…,"field":…}} — with {@code isError}
 * set. The reason is said once, as {@link McpFailureSaidOnce} requires; any
 * other failure is rendered exactly as before.
 *
 * <p>JSON in the text rather than in {@code structuredContent}: a client may
 * read structured content against the tool's declared output schema, and a
 * refusal is not the shape of the answer it refused. Every MCP client shows
 * the text; one that parses it has the code without parsing a sentence.
 *
 * <p>Spring AI's {@link SyncMcpToolMethodCallback} is final, so this is its
 * sibling: the same base class and the same {@link #apply} (Spring AI 2.0.1),
 * with the one rendering that differs. The method, bean and return mode it was
 * built with are protected state with no accessor, so they are read
 * reflectively, once, at startup. When that cannot be done — a Spring AI that
 * changed its fields — the original callback stands, and the refusal falls
 * back to its sentence; nothing fails.
 */
final class CodedRefusals extends AbstractSyncMcpToolMethodCallback<McpSyncServerExchange, McpSyncRequestContext>
        implements BiFunction<McpSyncServerExchange, CallToolRequest, CallToolResult> {

    private static final Logger log = LoggerFactory.getLogger(CodedRefusals.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private CodedRefusals(ReturnMode returnMode, Method toolMethod, Object toolObject) {
        super(returnMode, toolMethod, toolObject);
    }

    /** {@code handler} rebuilt to say its refusals' codes, or {@code handler} itself when it cannot be. */
    static BiFunction<McpSyncServerExchange, CallToolRequest, CallToolResult> coded(
            BiFunction<McpSyncServerExchange, CallToolRequest, CallToolResult> handler) {
        if (handler == null || handler.getClass() != SyncMcpToolMethodCallback.class) {
            return handler;
        }
        try {
            return new CodedRefusals((ReturnMode) read(handler, "returnMode"), (Method) read(handler, "toolMethod"),
                    read(handler, "toolObject"));
        } catch (ReflectiveOperationException | RuntimeException unreadable) {
            log.warn("MCP refusals will carry their sentence but not their code: {}", unreadable.toString());
            return handler;
        }
    }

    private static Object read(Object callback, String field) throws ReflectiveOperationException {
        var f = AbstractMcpToolMethodCallback.class.getDeclaredField(field);
        f.setAccessible(true);
        return f.get(callback);
    }

    /** {@link SyncMcpToolMethodCallback#apply}, as Spring AI 2.0.1 has it. */
    @Override
    public CallToolResult apply(McpSyncServerExchange exchange, CallToolRequest request) {
        validateSyncRequest(request);
        try {
            return processResult(callMethod(buildMethodArguments(exchange, request.arguments(), request)));
        } catch (UndeclaredThrowableException | McpError protocolLevel) {
            throw protocolLevel;
        } catch (RuntimeException e) {
            return createSyncErrorResult(e);
        }
    }

    @Override
    protected boolean isExchangeOrContextType(Class<?> paramType) {
        return McpSyncServerExchange.class.isAssignableFrom(paramType)
                || McpSyncRequestContext.class.isAssignableFrom(paramType)
                || McpTransportContext.class.isAssignableFrom(paramType);
    }

    @Override
    protected McpSyncRequestContext createRequestContext(McpSyncServerExchange exchange, CallToolRequest request) {
        return DefaultMcpSyncRequestContext.builder().request(request).exchange(exchange).build();
    }

    @Override
    protected McpTransportContext resolveTransportContext(McpSyncServerExchange exchange) {
        return exchange.transportContext();
    }

    @Override
    protected CallToolResult createSyncErrorResult(Exception e) {
        if (e instanceof RefusedException refused) {
            return refusal(refused);
        }
        if (e instanceof SessionStateRefusal s && s.state() != null) {
            return sessionState(e.getMessage(), s);
        }
        return super.createSyncErrorResult(e);
    }

    /** No call of the agent's moves a session in either of these again. */
    static final String SESSION_NOT_RESUMABLE = "SESSION_NOT_RESUMABLE";
    /** The session is in a state the call cannot act on, but one the agent may still move it out of. */
    static final String SESSION_STATE_CONFLICT = "SESSION_STATE_CONFLICT";

    /**
     * A refusal because of a session's state, with the session and the state (Labeeb, 13 November 2026): a client
     * learns that a session is terminal without parsing a sentence, and stops resuming it.
     */
    static CallToolResult sessionState(String message, SessionStateRefusal refused) {
        var state = refused.state();
        var terminal = state == SessionState.CLOSING || state == SessionState.CLOSED;
        var said = new LinkedHashMap<String, Object>();
        said.put("ok", false);
        said.put("code", terminal ? SESSION_NOT_RESUMABLE : SESSION_STATE_CONFLICT);
        said.put("message", message);
        if (refused.sessionId() != null) {
            said.put("sessionId", refused.sessionId());
        }
        said.put("state", state.name());
        said.put("terminal", terminal);
        if (state == SessionState.CLOSING) {
            said.put("awaitingSeal", true);
            said.put("remedy", "Stop resuming or syncing this session; nothing you send moves it again. It waits for "
                    + "a person at ISC to seal its transcript, and if nobody does, EdrakQi closes it when the seal "
                    + "lapses. Read edrak.session_events for it at most once a day: a SESSION_CONTROL event with "
                    + "control CLOSED says it has ended, and nothingMoreExpected true says stop reading it. Open a "
                    + "new session for the contact's next piece of work; this one does not block it.");
        } else if (state == SessionState.CLOSED) {
            said.put("remedy", "Stop resuming or syncing this session; it has ended. Open a new session for the "
                    + "contact's next piece of work.");
        }
        return new CallToolResult(List.of(new TextContent(null, JSON.writeValueAsString(said), null)), true, null,
                null);
    }

    /** The refusal as the agent reads it: one JSON object, the code first. */
    static CallToolResult refusal(RefusedException refused) {
        var said = new LinkedHashMap<String, Object>();
        said.put("code", refused.code());
        said.put("message", refused.getMessage());
        if (refused.remedy() != null) {
            said.put("remedy", refused.remedy());
        }
        if (refused.field() != null) {
            said.put("field", refused.field());
        }
        return new CallToolResult(List.of(new TextContent(null, JSON.writeValueAsString(said), null)), true, null,
                null);
    }
}
