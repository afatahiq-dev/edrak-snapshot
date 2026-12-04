package com.isc.edrak.enrichment;

import com.isc.edrak.domain.DomainRegistryService;
import com.isc.edrak.enrichment.actor.RateWindow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * Helix confirms a domain (the owner, 28 November 2026: "implement the process the same as approving pains — if Helix
 * confirms it is a domain anywhere, approve it with no further approval").
 *
 * <p>On a timer, each business domain waiting for a decision — its newest version PROPOSED, never confirmed — is asked
 * about once (DOMAIN_DEFINITION): is this a real area of business somewhere in the world? When Helix says it is, and
 * names where, the worker confirms it on that judgement in EdrakQi's name ({@link DomainRegistryService#confirmOnHelix}).
 * When it says not, the domain stays PROPOSED with Helix's reason on the console, where a person may still confirm or
 * reject it.
 *
 * <p>One at a time: Helix answers one run at a time, and refuses the rest while it is busy (28 November 2026, seven
 * asks in the same second, six refused). So a pass queues at most one ask, and none while a domain ask is still waiting
 * or running; a busy refusal is asked again at the next pass.
 *
 * <p>Under the enrichment ceiling and the automatic switch, and an hourly allowance of its own
 * ({@code edrak.domain.helix-confirms.per-hour}). Off with {@code edrak.domain.helix-confirms.enabled=false}; with
 * {@code edrak.domain.helix-confirms.confirm=false} Helix is asked and its verdict kept, and nothing is confirmed.
 */
@Component
public class DomainDefinitionAsks {

    private static final Logger log = LoggerFactory.getLogger(DomainDefinitionAsks.class);

    private final EnrichmentWorker worker;
    private final EnrichmentDispatcher dispatcher;
    private final DomainRegistryService registry;
    private final RateWindow window;
    private final boolean enabled;
    private final JdbcTemplate jdbc;

    public DomainDefinitionAsks(EnrichmentWorker worker, EnrichmentDispatcher dispatcher,
                                DomainRegistryService registry, Clock clock, JdbcTemplate jdbc,
                                @Value("${edrak.domain.helix-confirms.enabled:true}") boolean enabled,
                                @Value("${edrak.domain.helix-confirms.per-hour:10}") int perHour) {
        this.worker = worker;
        this.dispatcher = dispatcher;
        this.registry = registry;
        this.window = new RateWindow(Math.max(0, perHour), clock);
        this.enabled = enabled;
        this.jdbc = jdbc;
    }

    /** Whether Helix is asked about proposed domains ({@code edrak.domain.helix-confirms.enabled}). */
    public boolean enabled() {
        return enabled;
    }

    /**
     * One pass: every domain waiting for a decision that Helix's judgement could confirm is offered to the worker, which
     * records an ask for the first not asked about yet (or whose ask failed a day ago, or because Helix was busy) as far as the hour has room.
     *
     * @return how many asks were queued: one at most
     */
    @Scheduled(fixedDelayString = "${edrak.domain.helix-confirms.every:PT10M}",
            initialDelayString = "${edrak.domain.helix-confirms.initial-delay:PT4M}")
    public int askAll() {
        if (!enabled || !dispatcher.automaticOn()) {
            return 0;
        }
        var queued = 0;
        try {
            if (inFlight()) {
                return 0;
            }
            for (var v : registry.awaitingDecision()) {
                var code = v.getDomain().getCode();
                if (!registry.helixMayConfirm(code, v.getVersion())) {
                    continue;
                }
                for (var id : worker.admitDomainDefinition(code, v.getVersion(), window)) {
                    dispatcher.enqueue(id);
                    queued++;
                }
                if (queued > 0) {
                    break;
                }
            }
        } catch (RuntimeException failure) {
            log.warn("The domains waiting for a decision could not be offered to Helix: {}", failure.getMessage());
        }
        if (queued > 0) {
            log.info("Helix is asked about {} proposed domain(s).", queued);
        }
        return queued;
    }

    /** A domain ask is still waiting for Helix or being answered. */
    private boolean inFlight() {
        var n = jdbc.queryForObject("select count(*) from enrichment_request where kind = 'DOMAIN_DEFINITION' "
                + "and status in ('PENDING', 'RUNNING')", Long.class);
        return n != null && n > 0;
    }
}
