package com.isc.edrak.console.model;

import com.isc.edrak.console.ConsoleChatProperties;
import com.isc.edrak.ecosystem.McpDirectoryService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.isc.edrak.ecosystem.McpEndpoint;
import com.isc.edrak.ecosystem.McpEndpointStore;

import java.util.UUID;

/**
 * Where LabeebLLM offers itself as a conversation model (ADR-048 stage 3).
 *
 * <p>It is built here rather than inside {@link SwitchableConversationModel}
 * because it needs EdrakQi's MCP directory and the person on whose behalf the
 * consult is made — things the model switch has no business holding. Naming an
 * endpoint is the whole of turning it on; with no endpoint named nothing is
 * offered, nothing is registered, and the default deployment is exactly as it
 * was.
 */
@Component
@ConditionalOnProperty(prefix = "edrak.console.chat", name = "enabled", havingValue = "true")
public class LabeebModelRegistration {

    private static final Logger log = LoggerFactory.getLogger(LabeebModelRegistration.class);

    public LabeebModelRegistration(ConsoleChatProperties properties, SwitchableConversationModel model,
                                    McpDirectoryService directory, McpEndpointStore endpoints,
                                    CallerIdentityResolver callers) {
        var labeeb = properties.labeeb();
        if (labeeb == null || !labeeb.named()) {
            return;
        }
        // Resolved when it is used, not when the application starts.
        //
        // The endpoint may be named by its id or by its name — and a name is
        // what a deployment can configure once for everywhere, since the id is
        // different in every environment. Resolving late also means the
        // enterprise can be registered on the MCPs page after EdrakQi is
        // already running, and the next turn finds it, with no restart.
        var resolved = new java.util.concurrent.atomic.AtomicReference<LabeebConversationModel>();
        model.offerLabeeb(() -> {
            var already = resolved.get();
            if (already != null) {
                return already;
            }
            var endpoint = endpointOf(endpoints, labeeb.endpoint().strip());
            if (endpoint == null) {
                return null;
            }
            // The adapter holds no connection and no secret: only which
            // endpoint to ask, and who to ask it as.
            var built = new LabeebConversationModel(directory, () -> caller(callers), endpoint,
                    labeeb.tool(), labeeb.language(), labeeb.model());
            resolved.compareAndSet(null, built);
            log.info("LabeebLLM carries the conversation through MCP {} ({})", endpoint,
                    labeeb.tool() == null || labeeb.tool().isBlank() ? LabeebConversationModel.DEFAULT_TOOL : labeeb.tool());
            return resolved.get();
        });
    }

    /** The endpoint a deployment named, by its id or by its name. */
    private static UUID endpointOf(McpEndpointStore endpoints, String named) {
        try {
            var byId = UUID.fromString(named);
            return endpoints.find(byId).map(McpEndpoint::id).orElse(null);
        } catch (IllegalArgumentException notAnId) {
            return endpoints.findByName(named).map(McpEndpoint::id).orElse(null);
        }
    }

    /**
     * Who the consult is audited as. The person is the right answer and is
     * available whenever the turn is still on the request's own thread; a turn
     * carried on another thread has no security context to read, and a consult
     * recorded against nobody would be worse than one recorded against the
     * service that made it.
     */
    private static CallerIdentity caller(CallerIdentityResolver callers) {
        try {
            return callers.current();
        } catch (RuntimeException noPersonHere) {
            return CallerIdentity.system("console-chat");
        }
    }
}
