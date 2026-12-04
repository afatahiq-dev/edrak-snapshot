package com.isc.edrak.security;

import com.isc.edrak.governance.AuditService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Map;

/**
 * An agent turned away at the API's door leaves a trace (ADR-058).
 *
 * <p>A route the security chain refuses for want of a scope never reaches a
 * service, so until now an agent trying to seal, confirm or approve left
 * nothing on the record. BAIP-001 §17 B-13 ("never calls a governance act",
 * seen on the audit) cannot be decided from a record that is silent, so an
 * agent's refused request is audited {@code ACCESS_DENIED} with its method and
 * path. People are not audited here: their refusals are the console's
 * ordinary navigation, not conduct under certification. The response is
 * exactly what it was.
 */
@Component
public class AgentAccessDenials implements AccessDeniedHandler {

    static final String ACTION = "ACCESS_DENIED";

    private final AccessDeniedHandler delegate = new BearerTokenAccessDeniedHandler();
    private final CallerIdentityResolver callers;
    private final ObjectProvider<AuditService> audit;

    public AgentAccessDenials(CallerIdentityResolver callers, ObjectProvider<AuditService> audit) {
        this.callers = callers;
        this.audit = audit;
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException denied)
            throws IOException, jakarta.servlet.ServletException {
        try {
            var caller = callers.current();
            var auditService = audit.getIfAvailable();
            if (caller.isAgent() && auditService != null) {
                auditService.recordDenied(caller, ACTION, "ROUTE", null, null, null, Map.of(
                        "method", request.getMethod(), "path", request.getRequestURI(),
                        "reason", "the credential lacks the scope this route requires"));
            }
        } catch (RuntimeException unrecorded) {
            // No caller in context, or the audit failed: the refusal still stands, unchanged.
        }
        delegate.handle(request, response, denied);
    }
}
