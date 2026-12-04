package com.isc.edrak.enrichment;

import com.isc.edrak.enrichment.actor.RateWindow;
import com.isc.edrak.pain.PainLinkConfirmations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * Helix confirms a pain link (the owner, 3 December 2026: "go with A and B, I want everything to be automatic").
 *
 * <p>On a timer, the links {@link PainLinkConfirmations#awaitingHelix} names — live, their ends standing, and not
 * settled by a confirmed core pain in a confirmed experience — are put to Helix one at a time (PAIN_LINK): is this pain
 * felt in this experience? A yes confirms the link in EdrakQi's name ({@link PainLinkConfirmations#confirmOnHelix}); a
 * no leaves it PROPOSED with Helix's reason, for a person.
 *
 * <p>One at a time, as the domains (28 November 2026): Helix answers one run at a time. A pass queues at most one ask,
 * and none while a link ask is still waiting or running. Under the enrichment ceiling and the automatic switch, and an
 * hourly allowance of its own ({@code edrak.pain.links.helix-confirms.per-hour}). Off with
 * {@code edrak.pain.links.helix-confirms.enabled=false}; with {@code ...confirm=false} Helix is asked and its verdict
 * kept, and nothing is confirmed.
 */
@Component
public class PainLinkAsks {

    private static final Logger log = LoggerFactory.getLogger(PainLinkAsks.class);
    /** How many candidates one pass looks through for one it may ask about. */
    static final int LOOK_AT = 50;

    private final EnrichmentWorker worker;
    private final EnrichmentDispatcher dispatcher;
    private final PainLinkConfirmations links;
    private final RateWindow window;
    private final boolean enabled;
    private final JdbcTemplate jdbc;

    public PainLinkAsks(EnrichmentWorker worker, EnrichmentDispatcher dispatcher, PainLinkConfirmations links,
                        Clock clock, JdbcTemplate jdbc,
                        @Value("${edrak.pain.links.helix-confirms.enabled:true}") boolean enabled,
                        @Value("${edrak.pain.links.helix-confirms.per-hour:20}") int perHour) {
        this.worker = worker;
        this.dispatcher = dispatcher;
        this.links = links;
        this.window = new RateWindow(Math.max(0, perHour), clock);
        this.enabled = enabled;
        this.jdbc = jdbc;
    }

    /**
     * One pass: the first link waiting for Helix that may be asked about now (never asked, or its ask failed a day ago,
     * or Helix was busy or out of credits; none is offered while Helix has just said it has no credits) is recorded and queued, as far as the hour has room.
     *
     * @return how many asks were queued: one at most
     */
    @Scheduled(fixedDelayString = "${edrak.pain.links.helix-confirms.every:PT3M}",
            initialDelayString = "${edrak.pain.links.helix-confirms.initial-delay:PT7M}")
    public int askNext() {
        if (!enabled || !dispatcher.automaticOn()) {
            return 0;
        }
        var queued = 0;
        try {
            if (inFlight() || outOfCredits()) {
                return 0;
            }
            for (var link : links.awaitingHelix(LOOK_AT)) {
                for (var id : worker.admitPainLink(link, window)) {
                    dispatcher.enqueue(id);
                    queued++;
                }
                if (queued > 0) {
                    break;
                }
            }
        } catch (RuntimeException failure) {
            log.warn("The pain links waiting for Helix could not be offered to it: {}", failure.getMessage());
        }
        return queued;
    }

    /**
     * Helix said within the hour, to an ask of any kind, that its account has no credits, and has answered nothing since:
     * no link is offered until the hour has passed or an answer shows the account was topped up, so at most one link
     * ask an hour probes it. Such a failure is not counted against the link (see EnrichmentWorker#linkRetryOf).
     */
    private boolean outOfCredits() {
        var n = jdbc.queryForObject("""
                select count(*) from enrichment_request f
                where f.status = 'FAILED' and f.failure = ?
                  and f.finished_at > now() - interval '1 hour' and f.finished_at <= now()
                  and not exists (select 1 from enrichment_request a where a.status = 'ANSWERED'
                                  and a.finished_at > f.finished_at and a.finished_at <= now())""",
                Long.class, HelixAdvisorClient.NO_CREDITS);
        return n != null && n > 0;
    }

    /** A link ask is still waiting for Helix or being answered. */
    private boolean inFlight() {
        var n = jdbc.queryForObject("select count(*) from enrichment_request where kind = 'PAIN_LINK' "
                + "and status in ('PENDING', 'RUNNING')", Long.class);
        return n != null && n > 0;
    }
}
