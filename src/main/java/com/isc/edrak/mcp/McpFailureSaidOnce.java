package com.isc.edrak.mcp;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * A failure is said once on the MCP wire.
 *
 * <p>Spring AI renders a tool failure as the exception's own sentence, a line
 * separator, and then the root cause's sentence
 * ({@code AbstractSyncMcpToolMethodCallback#createSyncErrorResult}). An
 * exception thrown with no cause is its own root cause, so every refusal Edrak
 * states plainly — {@code Capability not found: isc.notify.sms} — reached
 * Labeeb's integration twice in a single text block. An enterprise reading the
 * wire cannot tell a stutter from two findings, so the echo is removed here,
 * at the one place every tool answer passes through, rather than by giving
 * twenty-eight methods a cause they do not have.
 *
 * <p>Only an exact echo is collapsed: a failure that genuinely carries two
 * different sentences keeps both.
 */
@Component
public class McpFailureSaidOnce implements BeanPostProcessor {

    /**
     * Lazily, because this is a {@link BeanPostProcessor} and anything it
     * injects eagerly is forced into existence before the context is ready.
     * The handlers it wraps do not run until a request arrives, by which time
     * everything is built.
     */
    private final ObjectProvider<com.isc.edrak.wire.WireTap> wire;
    private final ObjectProvider<com.isc.edrak.security.CallerIdentityResolver> callers;
    private final ObjectProvider<com.isc.edrak.session.delivery.DeliverySinks> bindings;

    public McpFailureSaidOnce(ObjectProvider<com.isc.edrak.wire.WireTap> wire,
                              ObjectProvider<com.isc.edrak.security.CallerIdentityResolver> callers) {
        this(wire, callers, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public McpFailureSaidOnce(ObjectProvider<com.isc.edrak.wire.WireTap> wire,
                              ObjectProvider<com.isc.edrak.security.CallerIdentityResolver> callers,
                              ObjectProvider<com.isc.edrak.session.delivery.DeliverySinks> bindings) {
        this.wire = wire;
        this.callers = callers;
        this.bindings = bindings;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (!(bean instanceof List<?> beans) || beans.isEmpty()
                || !beans.stream().allMatch(SyncToolSpecification.class::isInstance)) {
            return bean;
        }
        // Each handler is first rebuilt to say a refusal's code (CodedRefusals),
        // so what the capture records is what the agent receives.
        return beans.stream()
                .map(SyncToolSpecification.class::cast)
                .map(spec -> new SyncToolSpecification(spec.tool(), CodedRefusals.coded(spec.callHandler())))
                .map(spec -> new SyncToolSpecification(spec.tool(),
                        (exchange, request) -> captured(spec, exchange, request)))
                .toList();
    }

    /**
     * The one place every inbound tool answer passes through, and therefore the
     * only place the whole wire can be seen at once.
     *
     * <p>Until 5 October 2026 this method collapsed a duplicated error sentence
     * and recorded nothing, so EdrakQi could say that an agent called
     * {@code edrak.recall} and never what it asked or what came back. A refusal
     * is captured as a refusal rather than a failure: a tool that declines is
     * EdrakQi working, and conflating the two would make every governed "no"
     * look like a fault.
     *
     * <p>A thrown exception is recorded and then rethrown unchanged. The
     * capture observes; it does not handle.
     */
    private CallToolResult captured(SyncToolSpecification spec,
                                    io.modelcontextprotocol.server.McpSyncServerExchange exchange,
                                    io.modelcontextprotocol.spec.McpSchema.CallToolRequest request) {
        var tap = wire.getIfAvailable();
        if (tap == null || !tap.enabled()) {
            return saidOnce(spec.callHandler().apply(exchange, request));
        }
        var began = System.nanoTime();
        try {
            var answer = saidOnce(spec.callHandler().apply(exchange, request));
            tap.record(com.isc.edrak.wire.WireTap.Direction.INBOUND, name(request), caller(),
                    conversation(request, answer, boundTo(exchange)),
                    sessionOf(exchange), null, request == null ? null : request.arguments(),
                    said(answer), Boolean.TRUE.equals(answer == null ? null : answer.isError())
                            ? com.isc.edrak.wire.WireTap.Outcome.REFUSED
                            : com.isc.edrak.wire.WireTap.Outcome.ANSWERED,
                    null, millisSince(began));
            return answer;
        } catch (RuntimeException thrown) {
            tap.record(com.isc.edrak.wire.WireTap.Direction.INBOUND, name(request), caller(),
                    conversation(request, null, boundTo(exchange)),
                    sessionOf(exchange), null, request == null ? null : request.arguments(), null,
                    com.isc.edrak.wire.WireTap.Outcome.FAILED,
                    thrown.getClass().getSimpleName() + ": " + thrown.getMessage(), millisSince(began));
            throw thrown;
        }
    }


    /**
     * Which EdrakQi conversation this exchange belongs to.
     *
     * <p>This was {@code null} on every row the wire had ever written — 223 of
     * 223 on staging — so the console's "Conversation — SES-…" filter matched
     * nothing, ever, and a detail pane that had the session id sitting in its
     * own request body reported "named none". The wire recorded every call and
     * could not say which conversation any of them was part of.
     *
     * <p>It is read from the call rather than from {@code OriginSession},
     * deliberately. The capture runs after the handler returns, by which time
     * the origin has been unbound — which is why threading it through the
     * ThreadLocal looked obvious and produced null. The id is simply an
     * argument of every session tool, and for the one call that does not have
     * it yet, {@code relationship_open}, it is in the answer.
     *
     * <p>Parsed with a narrow pattern rather than a JSON reader: this runs on
     * every tool call, the answer may be 175 KB, and a malformed body must cost
     * a missing id and never an exception on the request path.
     */
    static String conversation(io.modelcontextprotocol.spec.McpSchema.CallToolRequest request,
                                       CallToolResult answer) {
        return conversation(request, answer, null);
    }

    /**
     * The same, and for a call that names no session — {@code edrak.recall_experience},
     * {@code edrak.get_definitions} and the other reads take no {@code sessionId} —
     * the session the MCP channel it arrived on is bound to ({@code bound}),
     * as {@code relationship_open} or {@code relationship_resume} bound it.
     * 120 rows in a week went untagged before 19 October 2026 though their
     * channel tied them to one conversation. An argument still wins: it is
     * what the agent said it was doing.
     */
    public static String conversation(io.modelcontextprotocol.spec.McpSchema.CallToolRequest request,
                                      CallToolResult answer, String bound) {
        var named = named(request, answer);
        return named != null ? named : bound;
    }

    private static String named(io.modelcontextprotocol.spec.McpSchema.CallToolRequest request,
                                CallToolResult answer) {
        var arguments = request == null ? null : request.arguments();
        if (arguments != null && arguments.get("sessionId") instanceof String given && !given.isBlank()) {
            return given.strip();
        }
        // relationship_open names the conversation it just created.
        var said = said(answer);
        if (said == null) {
            return null;
        }
        var found = OPENED.matcher(said);
        return found.find() ? found.group(1) : null;
    }

    private static final java.util.regex.Pattern OPENED =
            java.util.regex.Pattern.compile("\"sessionId\"\\s*:\\s*\"(SES-[0-9]+)\"");

    /** The session this exchange's MCP channel is bound to, or null. */
    private String boundTo(io.modelcontextprotocol.server.McpSyncServerExchange exchange) {
        var sinks = bindings == null ? null : bindings.getIfAvailable();
        var channel = sessionOf(exchange);
        return sinks == null || channel == null ? null : sinks.boundTo(channel);
    }

    private static long millisSince(long began) {
        return (System.nanoTime() - began) / 1_000_000L;
    }

    private static String name(io.modelcontextprotocol.spec.McpSchema.CallToolRequest request) {
        return request == null ? null : request.name();
    }

    private static String sessionOf(io.modelcontextprotocol.server.McpSyncServerExchange exchange) {
        try {
            return exchange == null ? null : exchange.sessionId();
        } catch (RuntimeException noSession) {
            return null;
        }
    }

    private com.isc.edrak.security.CallerIdentity caller() {
        var resolver = callers.getIfAvailable();
        if (resolver == null) {
            return null;
        }
        try {
            return resolver.current();
        } catch (RuntimeException notAuthenticated) {
            // A call that never got as far as an identity is still traffic, and
            // an unattributed row is more useful than a missing one.
            return null;
        }
    }

    /** The answer as the agent received it, including a refusal's own words. */
    private static String said(CallToolResult answer) {
        if (answer == null) {
            return null;
        }
        var text = answer.content().stream()
                .filter(TextContent.class::isInstance)
                .map(TextContent.class::cast)
                .map(TextContent::text)
                .reduce((a, b) -> a + System.lineSeparator() + b)
                .orElse(null);
        if (text != null) {
            return text;
        }
        return answer.structuredContent() == null ? null : String.valueOf(answer.structuredContent());
    }

    static CallToolResult saidOnce(CallToolResult answer) {
        if (answer == null || !Boolean.TRUE.equals(answer.isError()) || answer.content().size() != 1
                || !(answer.content().getFirst() instanceof TextContent said)) {
            return answer;
        }
        var once = withoutTheEcho(said.text());
        if (once.equals(said.text())) {
            return answer;
        }
        return new CallToolResult(List.of(new TextContent(said.annotations(), once, said.meta())),
                answer.isError(), answer.structuredContent(), answer.meta());
    }

    /** The whole text, when it is one sentence separated from a copy of itself. */
    private static String withoutTheEcho(String said) {
        var separator = System.lineSeparator();
        var half = (said.length() - separator.length()) / 2;
        if (half <= 0) {
            return said;
        }
        var first = said.substring(0, half);
        return said.equals(first + separator + first) ? first : said;
    }
}
