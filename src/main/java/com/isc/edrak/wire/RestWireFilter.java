package com.isc.edrak.wire;

import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.ContentCachingRequestWrapper;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The wire hears REST.
 *
 * <p>The wire was MCP's alone: an agent that asked EdrakQi something over
 * {@code /api/v1} — opened a session, synced a turn, read a context package —
 * left an audit row naming the effect and nothing of what was said. On 17
 * October 2026 the owner asked for the whole conversation "on all levels,
 * stream and API". This is the API.
 *
 * <p><strong>Where it sits, and why.</strong> Ahead of Spring Security (whose
 * chain is registered at -100) and behind the correlation filter. Ahead of
 * security, because an attempt refused for its token is part of the
 * conversation — an agent whose credential expired is exactly the exchange a
 * validator wants to see — and the bearer filter answers that attempt without
 * going any further in. Behind correlation, so a REST row carries the same
 * correlation id as the audit rows the call produced. The caller is read
 * afterwards from the security context the bearer filter left on the request
 * ({@link RequestAttributeSecurityContextRepository}), because the
 * thread-local one is cleared on the way out.
 *
 * <p><strong>Whom it hears.</strong> The conversation between EdrakQi and
 * other agents. A call by any caller that is not a person is heard; a call
 * refused before anybody was identified is heard when it carried a bearer
 * token, because that is an agent (or a person) trying; a person's own calls
 * are heard only when {@code edrak.wire.rest.persons} is set, because the
 * console talking to its own server is not what the owner asked to see and is
 * most of the traffic.
 *
 * <p><strong>What it never hears.</strong> {@code /mcp} — the tool call is
 * already heard where it is answered, and hearing it here too would put every
 * exchange on the wire twice; anything outside {@code /api/} (actuator, the
 * console's static assets); the wire's own routes, whose reading would
 * otherwise record itself; and the routes that carry credentials by design —
 * signing in, agent keys, console accounts, an MCP peer's credential, an
 * account's activation and the access requests that can answer its link. A
 * capture of those would be the place to steal the credential from, however
 * well redacted, so they are not captured at all.
 *
 * <p><strong>Streams.</strong> A server-sent stream is one REST exchange — the
 * opening, with its status — and then frames, which are the stream channel's
 * to hear. So when the request goes async the row is written at once with no
 * body, and the response stops being copied.
 *
 * <p>And the wire's rule throughout: the capture never changes what it
 * observes. The request is read only as far as the controller read it; the
 * response is written through untouched; a failure to record is a log line;
 * an exception from the call is recorded and rethrown as it was.
 */
@Component
@Order(RestWireFilter.ORDER)
public class RestWireFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RestWireFilter.class);

    /** One ahead of Spring Security's chain (-100), well behind the correlation filter. */
    static final int ORDER = -101;

    /**
     * How much of each body is copied while the call is in flight. The tap
     * caps again when it stores; this bounds the memory one call can hold,
     * whatever it uploads or downloads.
     */
    static final int KEEP_BYTES = 1_048_576;

    /** {@code tool_name} is varchar(200). */
    private static final int TOOL_NAME_AT_MOST = 200;

    /** Routes never heard here, by prefix, each for the reason in the class note. */
    private static final List<String> NOT_HEARD = List.of(
            "/api/v1/wire", "/api/v1/console/wire",
            "/api/v1/console/session",
            "/api/v1/admin/agent-keys",
            "/api/v1/admin/console-accounts",
            // ADR-049 amendment 2: an activation link (and the password set with it), and a reissue that can answer one.
            "/api/v1/activation", "/api/v1/access-requests");

    /** An MCP peer's credential, under either route of the directory. */
    private static final Pattern A_CREDENTIAL = Pattern.compile("^/api/v1/(?:console/)?mcps/[^/]+/credential/?$");

    /** A session's public id, as it appears in a route or a body. */
    private static final Pattern A_SESSION = Pattern.compile("\\bSES-[0-9]{4,}\\b");

    /** A JSON string member, for redacting text that could not be parsed whole. */
    private static final Pattern A_MEMBER = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"?");

    private final WireTap tap;
    private final CallerIdentityResolver callers;
    private final ObjectMapper json;
    private final boolean persons;

    public RestWireFilter(WireTap tap, CallerIdentityResolver callers, ObjectMapper json,
                          @Value("${edrak.wire.rest.persons:false}") boolean persons) {
        this.tap = tap;
        this.callers = callers;
        this.json = json;
        this.persons = persons;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!tap.enabled()) {
            return true;
        }
        var path = request.getRequestURI().substring(request.getContextPath().length());
        if (!path.startsWith("/api/")) {
            return true;
        }
        if (NOT_HEARD.stream().anyMatch(p -> path.equals(p) || path.startsWith(p + "/"))
                || A_CREDENTIAL.matcher(path).matches()) {
            return true;
        }
        // Nothing heard without a bearer token is ever kept — an anonymous
        // call is either a permitted public read or a refusal of nobody — so
        // there is no reason to copy its bodies at all.
        return !carriesABearer(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        var asked = new ContentCachingRequestWrapper(request, KEEP_BYTES);
        var answered = new HeardResponse(response, KEEP_BYTES);
        var began = System.nanoTime();
        Throwable failed = null;
        try {
            chain.doFilter(asked, answered);
        } catch (IOException | ServletException | RuntimeException | Error thrown) {
            failed = thrown;
            throw thrown;
        } finally {
            heard(asked, answered, failed, (System.nanoTime() - began) / 1_000_000L);
        }
    }

    /** Builds and hands off the row. Never throws: see the class note. */
    private void heard(ContentCachingRequestWrapper request, HeardResponse response, Throwable failed,
                       long durationMs) {
        try {
            var stream = request.isAsyncStarted();
            if (stream) {
                // The opening is recorded now; what follows is frames.
                response.stopListening();
            }
            var caller = caller(request);
            if (caller == null ? !carriesABearer(request)
                    : caller.actorType() == ActorType.HUMAN && !persons) {
                return;
            }
            var status = failed != null && !response.isCommitted() ? 500 : response.getStatus();
            var outcome = failed != null || status >= 500 ? WireTap.Outcome.FAILED
                    : status >= 400 ? WireTap.Outcome.REFUSED : WireTap.Outcome.ANSWERED;

            var asked = new LinkedHashMap<String, Object>();
            asked.put("method", request.getMethod());
            asked.put("path", request.getRequestURI());
            var query = query(request.getQueryString());
            if (!query.isEmpty()) {
                asked.put("query", query);
            }
            var bodyText = body(request, asked);
            if (stream) {
                asked.put("stream", "opened; its frames are heard on the stream channel");
            }

            var answer = stream ? null : answer(response);
            tap.record(WireTap.Channel.REST, WireTap.Direction.INBOUND, route(request), caller,
                    session(request, bodyText), null, null, asked, answer, outcome,
                    errorText(response, failed, status), durationMs, status);
        } catch (RuntimeException notHeard) {
            log.warn("A REST exchange was not put on the wire: {}", notHeard.getMessage());
        }
    }

    private static boolean carriesABearer(HttpServletRequest request) {
        var authorization = request.getHeader("Authorization");
        return authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7);
    }

    /**
     * Who called, as the bearer filter established it. Null when nobody was
     * identified — no token, or one that was refused.
     */
    private CallerIdentity caller(HttpServletRequest request) {
        try {
            if (request.getAttribute(RequestAttributeSecurityContextRepository.DEFAULT_REQUEST_ATTR_NAME)
                    instanceof SecurityContext context && context.getAuthentication() != null
                    && context.getAuthentication().isAuthenticated()) {
                return callers.resolve(context.getAuthentication());
            }
        } catch (RuntimeException notAJwt) {
            // Anonymous, or a kind of authentication the resolver does not
            // map. Nobody identified, then.
        }
        return null;
    }

    /** {@code METHOD /route/{template}} when a handler matched; the raw path when none did. */
    private static String route(HttpServletRequest request) {
        var pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        var name = request.getMethod() + " " + (pattern == null ? request.getRequestURI() : pattern);
        return name.length() <= TOOL_NAME_AT_MOST ? name : name.substring(0, TOOL_NAME_AT_MOST);
    }

    /** The query as name → value (or values), so the tap redacts it by name like any argument. */
    private static Map<String, Object> query(String raw) {
        var query = new LinkedHashMap<String, Object>();
        if (raw == null || raw.isEmpty()) {
            return query;
        }
        for (var pair : raw.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            var at = pair.indexOf('=');
            var name = decode(at < 0 ? pair : pair.substring(0, at));
            var value = at < 0 ? "" : decode(pair.substring(at + 1));
            query.merge(name, value, (was, more) -> {
                var many = was instanceof List<?> list ? new ArrayList<Object>(list) : new ArrayList<Object>(List.of(was));
                many.add(more);
                return many;
            });
        }
        return query;
    }

    private static String decode(String text) {
        try {
            return URLDecoder.decode(text, StandardCharsets.UTF_8);
        } catch (RuntimeException malformed) {
            return text;
        }
    }

    /**
     * The body as the controller read it — never more: an unread body is left
     * unread, because reading it here could change what the controller sees.
     * JSON is kept as structure so the tap redacts it by name; a form likewise;
     * other text as text; anything else by its size alone. Returns the text,
     * for finding a session in it.
     */
    private String body(ContentCachingRequestWrapper request, Map<String, Object> asked) {
        var bytes = request.getContentAsByteArray();
        if (bytes.length == 0) {
            return null;
        }
        var type = request.getContentType() == null ? "" : request.getContentType().toLowerCase(Locale.ROOT);
        var whole = bytes.length < KEEP_BYTES || request.getContentLengthLong() == bytes.length;
        if (!textual(type)) {
            asked.put("body", "(" + (type.isEmpty() ? "untyped" : type) + ", " + request.getContentLengthLong()
                    + " bytes, not kept)");
            return null;
        }
        var text = new String(bytes, charset(request.getCharacterEncoding()));
        if (type.contains("json") && whole) {
            try {
                asked.put("body", json.readValue(bytes, Object.class));
                return text;
            } catch (RuntimeException notJson) {
                // Kept as text below, redacted the only way text can be.
            }
        }
        if (type.startsWith("application/x-www-form-urlencoded") && whole) {
            asked.put("body", query(text));
            return text;
        }
        asked.put("body", redacted(text));
        if (!whole) {
            asked.put("bodyBytes", request.getContentLengthLong());
        }
        return text;
    }

    /** The answer as sent, or a note of what it was when it is not text. */
    private String answer(HeardResponse response) {
        if (response.sent() == 0) {
            return null;
        }
        var type = response.getContentType() == null ? "" : response.getContentType().toLowerCase(Locale.ROOT);
        if (!type.isEmpty() && !textual(type)) {
            return "(" + type + ", " + response.sent() + " bytes, not kept)";
        }
        var kept = response.kept();
        // Whole JSON is redacted by the tap; a part of it cannot be parsed,
        // so its named secrets are struck out here first.
        return response.partial() ? redacted(kept) : kept;
    }

    private static boolean textual(String type) {
        return type.startsWith("text/") || type.contains("json") || type.contains("xml")
                || type.startsWith("application/x-www-form-urlencoded");
    }

    private static Charset charset(String name) {
        try {
            return name == null ? StandardCharsets.UTF_8 : Charset.forName(name);
        } catch (RuntimeException unknown) {
            return StandardCharsets.UTF_8;
        }
    }

    /**
     * Text that may be JSON but could not be parsed whole — a capped prefix —
     * with every string member under a secret-looking name struck out, by the
     * tap's own list of names.
     */
    static String redacted(String text) {
        if (text == null || text.indexOf('"') < 0) {
            return text;
        }
        var matcher = A_MEMBER.matcher(text);
        var out = new StringBuilder();
        while (matcher.find()) {
            var name = matcher.group(1);
            var secret = !"x".equals(WireTap.withoutSecrets(Map.<String, Object>of(name, "x")).get(name));
            matcher.appendReplacement(out, Matcher.quoteReplacement(
                    secret ? "\"" + name + "\":\"[redacted]\"" : matcher.group()));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /** The session this call belongs to: one named in its route, else one named in its body. */
    private static String session(HttpServletRequest request, String bodyText) {
        var inPath = A_SESSION.matcher(request.getRequestURI());
        if (inPath.find()) {
            return inPath.group();
        }
        if (bodyText != null) {
            var inBody = A_SESSION.matcher(bodyText);
            if (inBody.find()) {
                return inBody.group();
            }
        }
        return null;
    }

    /**
     * Why it did not answer, in the words available: the exception, or for a
     * refused credential the bearer challenge, which names the reason
     * ({@code invalid_token}, expired) and carries no secret.
     */
    private static String errorText(HttpServletResponse response, Throwable failed, int status) {
        if (failed != null) {
            return failed.getClass().getSimpleName() + (failed.getMessage() == null ? "" : ": " + failed.getMessage());
        }
        if (status == 401 || status == 403) {
            return response.getHeader("WWW-Authenticate");
        }
        return null;
    }
}
