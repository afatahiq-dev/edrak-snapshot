package com.isc.edrak.geometry;

import com.isc.edrak.observability.CorrelationId;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * Opens a turn around an inbound request, so a capture knows which
 * conversation it belongs to.
 *
 * <p>Registered last in the chain, after Spring Security, because the calling
 * agent's identity is the third-best answer to "which conversation is this"
 * and it does not exist until the token has been read.
 *
 * <p><strong>The attribution ladder, and its honesty.</strong> A console turn
 * does not reach recall in-process: the model drives EdrakQi's own MCP tools
 * over a fresh HTTP call carrying nothing but a per-chat bearer. So the exact
 * turn number lives on the other side of a hop this feature is not allowed to
 * change. Four answers are tried in order, and which one was used is written
 * into every row:
 *
 * <ol>
 *   <li>{@code X-Edrak-Case-Id} (with optional {@code X-Edrak-Turn}) — exact,
 *       and the way ISC drives an instrumented conversation.</li>
 *   <li>The conversation in the request path.</li>
 *   <li>The calling agent's registered identity. Console chats hold a key per
 *       chat, so this is one case per conversation with turns counted rather
 *       than known.</li>
 *   <li>The correlation id: one case per request, which is not a conversation
 *       and is labelled as such.</li>
 * </ol>
 */
final class GeometryTurnFilter extends OncePerRequestFilter {

    static final String HEADER_CASE = "X-Edrak-Case-Id";
    static final String HEADER_TURN = "X-Edrak-Turn";
    static final String HEADER_LANGUAGE = "X-Edrak-Language";

    private static final int MAX_LENGTH = 128;

    /**
     * The conversational routes, by the identifier they carry. Recall itself
     * has no conversation in its path, which is exactly why the ladder needs
     * its other rungs.
     */
    private static final Pattern CONVERSATION_PATH = Pattern.compile(
            "/api/v1/(?:console/chats|agent-chats|sessions)/([A-Za-z0-9._:-]{1,120})(?:/|$)");

    private final GeometryRecorder recorder;

    GeometryTurnFilter(GeometryRecorder recorder) {
        this.recorder = recorder;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        var turn = open(request);
        GeometryTurn.open(turn);
        try {
            chain.doFilter(request, response);
        } finally {
            // A vector produced and never spent — an open circuit breaker, a
            // failure after the encoder — is evidence about the run, so the
            // turn is flushed rather than discarded.
            recorder.flushPending(turn);
            GeometryTurn.close();
        }
    }

    private GeometryTurn open(HttpServletRequest request) {
        var correlation = CorrelationId.current();
        var language = sanitise(request.getHeader(HEADER_LANGUAGE));

        var declaredCase = sanitise(request.getHeader(HEADER_CASE));
        if (declaredCase != null) {
            return new GeometryTurn("CONVERSATION", declaredCase,
                    GeometryCapture.CaseSource.DECLARED, declaredTurn(request), correlation,
                    language);
        }
        var fromPath = pathCase(request);
        if (fromPath != null) {
            return new GeometryTurn("CONVERSATION", fromPath,
                    GeometryCapture.CaseSource.REQUEST_PATH, null, correlation, language);
        }
        var agent = callingAgent();
        if (agent != null) {
            return new GeometryTurn("CONVERSATION", agent,
                    GeometryCapture.CaseSource.CALLER_AGENT, null, correlation, language);
        }
        return new GeometryTurn("UNATTRIBUTED",
                correlation == null ? "unattributed" : correlation,
                GeometryCapture.CaseSource.CORRELATION, null, correlation, language);
    }

    private Integer declaredTurn(HttpServletRequest request) {
        var raw = request.getHeader(HEADER_TURN);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            var value = Integer.parseInt(raw.trim());
            return value <= 0 ? null : value;
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }

    private String pathCase(HttpServletRequest request) {
        var uri = request.getRequestURI();
        if (uri == null) {
            return null;
        }
        var matcher = CONVERSATION_PATH.matcher(uri);
        return matcher.find() ? matcher.group(1) : null;
    }

    /**
     * The agent claim, read straight from the token rather than through
     * {@code CallerIdentityResolver}, which raises on an unauthenticated
     * request. A filter that can refuse a request is a filter that changed
     * behaviour, and this one may not.
     */
    private String callingAgent() {
        try {
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            if (!(authentication instanceof JwtAuthenticationToken token)) {
                return null;
            }
            return sanitise(token.getToken().getClaimAsString("agent_id"));
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** Caller-supplied text that lands in a stored row: capped and narrowed. */
    private String sanitise(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return null;
        }
        var trimmed = candidate.trim();
        if (trimmed.length() > MAX_LENGTH) {
            trimmed = trimmed.substring(0, MAX_LENGTH);
        }
        return trimmed.replaceAll("[^A-Za-z0-9._:@-]", "_");
    }
}
