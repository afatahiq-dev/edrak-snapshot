package com.isc.edrak.directed;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.TranscriptAttachments;
import com.isc.edrak.session.delivery.DeliveryProfile;
import com.isc.edrak.session.delivery.McpNotificationSink;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Where the relationship layer meets the BAIP-001 profile without depending
 * on it (ADR-055):
 * <ul>
 *   <li>a seal, by either route, seals the decomposition map inside the
 *       transcript, and the profile records the seal (§5.2);</li>
 *   <li>a directed session bound over MCP is reached as
 *       {@code notifications/edrak/directive} (§9.1).</li>
 * </ul>
 */
@Component
public class DirectedSessionProfile implements TranscriptAttachments, DeliveryProfile {

    public static final String ATTACHMENT = "decomposition-map";

    private final DirectedSessionRepository repository;
    private final DirectedSessionService service;

    public DirectedSessionProfile(DirectedSessionRepository repository, DirectedSessionService service) {
        this.repository = repository;
        this.service = service;
    }

    @Override
    @Transactional
    public List<Map<String, Object>> attachmentsFor(String sessionPublicId) {
        var d = repository.findBySessionPublicId(sessionPublicId).orElse(null);
        if (d == null) {
            return List.of();
        }
        if (d.getState() == DirectedState.WITHDRAWN) {
            throw new RefusedException("CONSENT_WITHDRAWN", 409, sessionPublicId + " was withdrawn by the expert: its "
                    + "turns are kept and never sealed (BAIP-001 §12.4).", "Nothing to seal.");
        }
        var sha = service.freeze(d);
        var line = new LinkedHashMap<String, Object>();
        line.put("attachment", ATTACHMENT);
        line.put("profile", DirectedSession.PROFILE);
        line.put("objective", d.getObjectiveRef() + "@" + d.getObjectiveVersion());
        line.put("eoc", d.getEocRef());
        line.put("eocSha256", d.getEocSha256());
        line.put("consent", d.getConsent().name());
        line.put("consentTurn", d.getConsentTurnRef());
        line.put("mapVersion", d.getMapVersion());
        line.put("mapSha256", sha);
        line.put("map", d.getDecompositionMap());
        return List.of(line);
    }

    @Override
    public void sealed(String sessionPublicId, String sourcePublicId, CallerIdentity by) {
        service.sealed(sessionPublicId, sourcePublicId, by);
    }

    @Override
    public String mcpMethodFor(String sessionPublicId) {
        return service.isDirected(sessionPublicId) ? McpNotificationSink.METHOD_DIRECTIVE : null;
    }
}
