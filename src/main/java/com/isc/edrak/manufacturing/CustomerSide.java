package com.isc.edrak.manufacturing;

import com.isc.edrak.acquisition.FacetInsistence;
import com.isc.edrak.directed.DirectedSessionRepository;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.OneConversationEach;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * The customer side of a confirmed experience's missing facets (ADR-093, part 7): where Labeeb or Nawaar hold a
 * conversation in the experience's area, the existing insistence (ACQUISITION_REQUEST, then FILL_FACET in the
 * conversation's next move) tells them what it is missing, so the people they talk to can say how it is for them.
 *
 * <p>Raised once per experience version in each conversation, as the insistence always is. The expert's path never
 * waits for it: what the customers say arrives as proposals beside the expert's, and a person confirms either.
 */
@Component
public class CustomerSide {

    private static final Logger log = LoggerFactory.getLogger(CustomerSide.class);

    private final ObjectProvider<FacetInsistence> insistence;
    private final ObjectProvider<AgentSessionService> sessions;
    private final ObjectProvider<DirectedSessionRepository> directed;

    public CustomerSide(ObjectProvider<FacetInsistence> insistence, ObjectProvider<AgentSessionService> sessions,
                        ObjectProvider<DirectedSessionRepository> directed) {
        this.insistence = insistence;
        this.sessions = sessions;
        this.directed = directed;
    }

    /**
     * Raises the missing facets in one live conversation of each agent that holds one in these areas.
     *
     * @return the conversations ({@code SES-}) that hold the ask now
     */
    public List<String> insist(String experienceRef, List<String> areas, long version) {
        var insist = insistence.getIfAvailable();
        var live = sessions.getIfAvailable();
        if (insist == null || live == null || areas.isEmpty()) {
            return List.of();
        }
        var out = new ArrayList<String>();
        try {
            var directedSessions = directed.getIfAvailable();
            var candidates = live.openSessions().stream()
                    .filter(s -> s.getState().isLive())
                    .filter(s -> s.getAgentClass() == AgentClass.ENTERPRISE_AGENT
                            || s.getAgentClass() == AgentClass.BUSINESS_AGENT)
                    .filter(s -> s.getDomainScope() != null && s.getDomainScope().stream().anyMatch(areas::contains))
                    .filter(s -> directedSessions == null
                            || directedSessions.findBySessionPublicId(s.getPublicId()).isEmpty())
                    .toList();
            for (var s : OneConversationEach.from(candidates)) {
                try {
                    insist.insist(s.getPublicId(), experienceRef, ManufacturingEngine.system());
                    out.add(s.getPublicId());
                } catch (RuntimeException failed) {
                    log.warn("The missing facets of {} v{} did not reach {}: {}", experienceRef, version,
                            s.getPublicId(), failed.getMessage());
                }
            }
        } catch (RuntimeException failed) {
            log.warn("The customer side of {} could not be read: {}", experienceRef, failed.getMessage());
        }
        return List.copyOf(out);
    }
}
