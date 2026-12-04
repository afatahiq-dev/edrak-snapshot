package com.isc.edrak.session.delivery;

import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Watches the MCP endpoint and tells {@link McpSessionRegistry} what the
 * transport did, so a push can know whether it reached an open stream.
 *
 * <p>A filter rather than a hook in the transport, because the transport has
 * none that sees all of it: Spring AI's {@code WebMvcStreamableServerTransportProvider}
 * is final, its session map and the streams on it are private, and the SDK's
 * session factory sees a session born but not deleted, forgotten or its
 * stream broken. Every one of those is visible on the HTTP exchange, in the
 * protocol's own terms (the {@code Mcp-Session-Id} header, DELETE, 404, the
 * listening GET), so this reads them there and reaches into nothing private.
 *
 * <p>What it records:
 * <ul>
 *   <li>an initialize answered 200 with a session id: the session exists;</li>
 *   <li>a DELETE answered 200 or 404, or any request answered 404 for its
 *       session id: the session is gone;</li>
 *   <li>a listening GET (no {@code Last-Event-ID}; a replay GET is not one)
 *       that went asynchronous: a stream opened, ended when its request ends
 *       — completed, timed out or errored — and dead the moment a write on it
 *       fails, which the transport itself swallows;</li>
 *   <li>a POST on a session, from its arrival to the end of its response
 *       (the request's own end, or its asynchronous end when it answers on a
 *       stream): an answer in flight, which a push channel bound while it was
 *       being answered waits for ({@link McpSessionRegistry#afterAnswersInFlight}).</li>
 * </ul>
 */
public class McpSessionFilter extends OncePerRequestFilter {

    static final String SESSION_HEADER = "Mcp-Session-Id";
    static final String LAST_EVENT_ID = "Last-Event-ID";

    private final McpSessionRegistry registry;

    public McpSessionFilter(McpSessionRegistry registry) {
        this.registry = registry;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var sessionId = request.getHeader(SESSION_HEADER);
        var method = request.getMethod();
        var listening = "GET".equals(method) && sessionId != null && request.getHeader(LAST_EVENT_ID) == null;
        McpSessionRegistry.Stream stream = null;
        var out = response;
        if (listening) {
            stream = new McpSessionRegistry.Stream();
            out = new WatchedResponse(response, stream);
        }

        var answer = "POST".equals(method) && sessionId != null ? registry.answering(sessionId) : null;
        try {
            chain.doFilter(request, out);
        } finally {
            if (answer != null) {
                if (request.isAsyncStarted()) {
                    request.getAsyncContext().addListener(new Answered(answer));
                } else {
                    // The answer's bytes leave before anything waiting on it is released: completing first let a
                    // push on the listening stream reach the agent ahead of the answer it follows (13 November
                    // 2026). A client that has gone cannot be flushed to; its answer still counts as ended.
                    try {
                        if (!response.isCommitted()) {
                            response.flushBuffer();
                        }
                    } catch (IOException | RuntimeException gone) {
                        // Nothing to deliver to; release what waits all the same.
                    }
                    answer.complete(null);
                }
            }
        }

        var status = response.getStatus();
        if (sessionId == null) {
            if ("POST".equals(method) && status == HttpServletResponse.SC_OK) {
                // Only an initialize is answered with a session id to a request that had none.
                registry.created(response.getHeader(SESSION_HEADER));
            }
            return;
        }
        if (status == HttpServletResponse.SC_NOT_FOUND
                || ("DELETE".equals(method) && status == HttpServletResponse.SC_OK)) {
            registry.gone(sessionId);
            return;
        }
        if (listening && request.isAsyncStarted() && status == HttpServletResponse.SC_OK) {
            var opened = registry.streamOpened(sessionId);
            ((WatchedResponse) out).watch(opened);
            request.getAsyncContext().addListener(new Ended(sessionId, opened));
        }
    }

    /** The end of a POST answered on a stream is the end of its answer, however it came. */
    private static final class Answered implements AsyncListener {

        private final java.util.concurrent.CompletableFuture<Void> answer;

        Answered(java.util.concurrent.CompletableFuture<Void> answer) {
            this.answer = answer;
        }

        @Override
        public void onComplete(AsyncEvent event) {
            answer.complete(null);
        }

        @Override
        public void onTimeout(AsyncEvent event) {
            answer.complete(null);
        }

        @Override
        public void onError(AsyncEvent event) {
            answer.complete(null);
        }

        @Override
        public void onStartAsync(AsyncEvent event) {
            // Started once; nothing to follow.
        }
    }

    /** The end of a listening GET's request is the end of its stream, however it came. */
    private final class Ended implements AsyncListener {

        private final String sessionId;
        private final McpSessionRegistry.Stream stream;

        Ended(String sessionId, McpSessionRegistry.Stream stream) {
            this.sessionId = sessionId;
            this.stream = stream;
        }

        @Override
        public void onComplete(AsyncEvent event) {
            registry.streamEnded(sessionId, stream);
        }

        @Override
        public void onTimeout(AsyncEvent event) {
            registry.streamEnded(sessionId, stream);
        }

        @Override
        public void onError(AsyncEvent event) {
            registry.streamEnded(sessionId, stream);
        }

        @Override
        public void onStartAsync(AsyncEvent event) {
            // A listening stream is started once; nothing to follow.
        }
    }

    /**
     * The listening GET's response, whose writes report their failure. The
     * transport catches a failed write and carries on as if it had gone; this
     * is where the failure is still visible.
     */
    private static final class WatchedResponse extends HttpServletResponseWrapper {

        private volatile McpSessionRegistry.Stream stream;
        private ServletOutputStream body;

        WatchedResponse(HttpServletResponse response, McpSessionRegistry.Stream provisional) {
            super(response);
            this.stream = provisional;
        }

        void watch(McpSessionRegistry.Stream registered) {
            this.stream = registered;
        }

        @Override
        public ServletOutputStream getOutputStream() throws IOException {
            if (body == null) {
                body = new Watched(super.getOutputStream());
            }
            return body;
        }

        private final class Watched extends ServletOutputStream {

            private final ServletOutputStream real;

            Watched(ServletOutputStream real) {
                this.real = real;
            }

            @Override
            public void write(int b) throws IOException {
                try {
                    real.write(b);
                } catch (IOException failed) {
                    stream.writeFailed();
                    throw failed;
                }
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                try {
                    real.write(b, off, len);
                } catch (IOException failed) {
                    stream.writeFailed();
                    throw failed;
                }
            }

            @Override
            public void flush() throws IOException {
                try {
                    real.flush();
                } catch (IOException failed) {
                    stream.writeFailed();
                    throw failed;
                }
            }

            @Override
            public void close() throws IOException {
                real.close();
            }

            @Override
            public boolean isReady() {
                return real.isReady();
            }

            @Override
            public void setWriteListener(WriteListener listener) {
                real.setWriteListener(listener);
            }
        }
    }
}
