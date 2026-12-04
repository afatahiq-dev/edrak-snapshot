package com.isc.edrak.enrichment;

import com.isc.edrak.common.Classification;
import com.isc.edrak.opportunity.OpportunityProperties;
import com.isc.edrak.pain.AdvisorDisclosure;
import com.isc.edrak.pain.PainObservations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

/**
 * Every confirmed pain is weighed (ADR-090; owner, 27 October 2026: "I need helix to weigh the pain even for the
 * domain expert and find what the globe is saying about it and what experiences have been built up to solve it").
 *
 * <p>On 27 October 2026 none of production's 21 CONFIRMED pains had been weighed: Helix was asked only about a new
 * pain brought outside a directed session, never about one matched, corroborated, proposed from the console or over
 * REST, corrected, merged or confirmed. A confirmation now asks ({@link AutomaticEnrichment#onRecorded}); this asks the
 * rest, under the pains' own allowance and never all at once:
 *
 * <ul>
 *   <li><b>Catch-up</b> ({@link #catchUp}): every {@code catch-up-every} (an hour), the oldest confirmed live pains
 *       never weighed with the world view — at most {@code catch-up-per-hour} (3, below the pains' allowance of 8), and
 *       an expert's only as the confirmed EOC-001 Article 11 allows.</li>
 *   <li><b>An expert's proposed statement</b> ({@link #proposedCatchUp}): while the Article 11 in force lets an
 *       expert's statement be weighed while it is still proposed (v3, ADR-090 amendment 1), every
 *       {@code catch-up-every} the oldest live expert pains never weighed and never confirmed, at most
 *       {@code proposed-catch-up-per-hour} (0, off, until the owner sets it) of them, weighed as NEW: their statement and area alone. Without it a
 *       pain an expert brought before the article took effect was never weighed, since a proposed pain is weighed only
 *       when it is brought.</li>
 *   <li><b>Refused, asked again</b> ({@link #refusedAgain}): every {@code catch-up-every}, the pending pains whose
 *       newest wording's weighing reached Helix and failed — at most {@code refused-again-per-hour} (10) while Helix
 *       answers, and a single one while it is refusing everything, to find out whether it answers again (23 November
 *       2026: 43 pains sat unweighed after Helix refused from 12 November, never asked again).</li>
 *   <li><b>Reworded, never weighed</b> ({@link #rewordedCatchUp}): every {@code catch-up-every}, the pending pains
 *       an earlier wording of which Helix answered on, whose newest wording was never asked about — at most
 *       {@code reworded-per-hour} (10), none while Helix is refusing everything, as REVISED (24 November 2026: seven
 *       pains Helix weighed real and core were reworded before a rewording was weighed, and sat proposed).</li>
 *   <li><b>Demand</b> ({@link #onObserved}): when the people who met a confirmed pain at least doubled and grew by
 *       three or more since it was last weighed, or reached the customers a candidate needs, it is weighed again
 *       ({@code DEMAND:n}).</li>
 * </ul>
 *
 * <p>A round tells as many as its hourly setting allows; there is no other cap per round (the owner, 6 November
 * 2026: Helix limits from its side).
 *
 * <p>Only tells: the actors decide, record and ask, as for every automatic request.
 */
@Component
public class PainWeighings {

    private static final Logger log = LoggerFactory.getLogger(PainWeighings.class);

    private final EnrichmentDispatcher dispatcher;
    private final EnrichmentRequestRepository requests;
    private final EnrichmentProperties properties;
    private final PainObservations observations;
    private final AdvisorDisclosure disclosure;
    private final OpportunityProperties thresholds;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final int perHour;
    private final int proposedPerHour;

    public PainWeighings(EnrichmentDispatcher dispatcher, EnrichmentRequestRepository requests,
                         EnrichmentProperties properties, PainObservations observations, AdvisorDisclosure disclosure,
                         OpportunityProperties thresholds, JdbcTemplate jdbc, Clock clock,
                         @Value("${edrak.enrichment.catch-up-per-hour:3}") int perHour,
                         @Value("${edrak.enrichment.proposed-catch-up-per-hour:0}") int proposedPerHour) {
        this.dispatcher = dispatcher;
        this.requests = requests;
        this.properties = properties;
        this.observations = observations;
        this.disclosure = disclosure;
        this.thresholds = thresholds;
        this.jdbc = jdbc;
        this.clock = clock;
        this.perHour = Math.max(0, perHour);
        this.proposedPerHour = Math.max(0, proposedPerHour);
    }

    @Scheduled(fixedDelayString = "${edrak.enrichment.catch-up-every:PT1H}",
            initialDelayString = "${edrak.enrichment.catch-up-initial-delay:PT10M}")
    public void scheduled() {
        try {
            var asked = catchUp();
            if (!asked.isEmpty()) {
                log.info("Confirmed pains never weighed with the world view are weighed now: {}.", asked);
            }
        } catch (RuntimeException failed) {
            log.warn("Confirmed pains were not caught up for Helix: {}", failed.getMessage());
        }
        try {
            var asked = refusedAgain();
            if (!asked.isEmpty()) {
                log.info("Pending pains Helix did not weigh are asked again: {}.", asked);
            }
        } catch (RuntimeException failed) {
            log.warn("Pending pains Helix did not weigh were not asked again: {}", failed.getMessage());
        }
        try {
            var asked = rewordedCatchUp();
            if (!asked.isEmpty()) {
                log.info("Reworded pains whose newest wording was never weighed are weighed now: {}.", asked);
            }
        } catch (RuntimeException failed) {
            log.warn("Reworded pains were not caught up for Helix: {}", failed.getMessage());
        }
        try {
            var asked = proposedCatchUp();
            if (!asked.isEmpty()) {
                log.info("Experts' proposed pains never weighed are weighed now, their statement alone: {}.", asked);
            }
        } catch (RuntimeException failed) {
            log.warn("Experts' proposed pains were not caught up for Helix: {}", failed.getMessage());
        }
    }

    /**
     * The oldest live pains an expert was heard on that no person has confirmed and that were never weighed, at most
     * {@code proposed-catch-up-per-hour}, told to the actors as NEW — only while the Article 11 in force lets an
     * expert's proposed statement be weighed ({@link AdvisorDisclosure#amendedForProposed}; v3, in force from 9 November
     * 2026 in production). Passed over: a pain an outside agent proposed, one above the ceiling, one being weighed,
     * weighed or answered in any version, and one whose newest version was asked as NEW already — unless every such
     * ask failed on Helix's side at least {@code EnrichmentWorker.NEW_RETRY_AFTER} ago, fewer than
     * {@code EnrichmentWorker.NEW_ATTEMPTS} times (the owner, 6 November 2026: retry them automatically). The weighing is decided and sent as any NEW one is: Article 11 asked
     * again at each step, the pains' allowance, a near-identical wording weighed in the last day. Returns the pains
     * told.
     */
    public List<String> proposedCatchUp() {
        if (proposedPerHour == 0 || !dispatcher.automaticOn() || !disclosure.amendedForProposed()) {
            return List.of();
        }
        var since = refusals == null ? null : refusals.lastAnswered(clock.instant());
        var rows = jdbc.queryForList(AdvisorDisclosure.EXPERT_PAINS + """
                select p.public_id, v.version, v.classification,
                       (select max(a.requested_at) from enrichment_request a where a.kind = 'PAIN_WEIGHT'
                           and a.trigger = 'AUTOMATIC' and a.input->>'painRef' = p.public_id
                           and a.input->>'painVersion' = v.version::text
                           and coalesce(a.input->>'basis', 'NEW') = 'NEW') as last_asked,
                       (select count(*) from enrichment_request a where a.kind = 'PAIN_WEIGHT'
                           and a.trigger = 'AUTOMATIC' and a.input->>'painRef' = p.public_id
                           and a.input->>'painVersion' = v.version::text
                           and coalesce(a.input->>'basis', 'NEW') = 'NEW' and a.requested_at >= ?) as attempts
                  from pain p
                join expert_pain e on e.id = p.id
                join pain_version v on v.pain_id = p.id and v.state = 'PROPOSED'
                where p.merged_into is null and p.archived_at is null and v.origin <> 'EXTERNAL_AGENT'
                  and v.version = (select max(x.version) from pain_version x where x.pain_id = p.id)
                  and not exists (select 1 from pain_version c where c.pain_id = p.id and c.state = 'CONFIRMED')
                  and not exists (select 1 from enrichment_request r where r.kind = 'PAIN_WEIGHT'
                                  and r.input->>'painRef' = p.public_id
                                  and (r.status in ('PENDING', 'RUNNING', 'ANSWERED')
                                       or (r.trigger = 'AUTOMATIC'
                                           and r.input->>'painVersion' = v.version::text
                                           and coalesce(r.input->>'basis', 'NEW') = 'NEW'
                                           and (r.status <> 'FAILED' or r.requested_at >= ?
                                                or (r.failure = ? and r.requested_at >= ?)))))
                  and (select count(*) from enrichment_request r where r.kind = 'PAIN_WEIGHT'
                       and r.trigger = 'AUTOMATIC' and r.input->>'painRef' = p.public_id
                       and r.input->>'painVersion' = v.version::text
                       and coalesce(r.input->>'basis', 'NEW') = 'NEW') < ?
                order by v.proposed_at nulls last, p.public_id""",
                Timestamp.from(since == null ? java.time.Instant.EPOCH : since),
                Timestamp.from(clock.instant().minus(EnrichmentWorker.NEW_RETRY_AFTER)), EnrichmentWorker.LIMIT_REACHED,
                Timestamp.from(clock.instant().minus(EnrichmentWorker.PAIN_WEIGHT_DAY)), EnrichmentWorker.NEW_ATTEMPTS);
        var told = new ArrayList<String>();
        for (var row : rows) {
            if (told.size() >= proposedPerHour) {
                break;
            }
            try {
                if (!properties.admits(Classification.valueOf(String.valueOf(row.get("classification"))))) {
                    continue;
                }
            } catch (IllegalArgumentException unknown) {
                continue;
            }
            if (row.get("last_asked") instanceof Timestamp last && !EnrichmentWorker.retryDue(last.toInstant(),
                    ((Number) row.get("attempts")).longValue(), clock.instant())) {
                // Asked and failed: the worker asks again only once the wait after its asks is over (23 November 2026).
                continue;
            }
            var ref = String.valueOf(row.get("public_id"));
            dispatcher.painWeight(ref, ((Number) row.get("version")).longValue(), WeighBasis.NEW);
            told.add(ref);
        }
        return told;
    }

    /** At most this many refused weighings are asked again an hour while Helix answers (23 November 2026). */
    private int refusedPerHour = 10;
    /** Whether Helix is refusing everything now; absent in a test that builds this by hand. */
    private HelixRefusals refusals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRefusedPerHour(@Value("${edrak.enrichment.refused-again-per-hour:10}") int refusedPerHour) {
        this.refusedPerHour = Math.max(0, refusedPerHour);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRefusals(HelixRefusals refusals) {
        this.refusals = refusals;
    }

    /**
     * The live pending pains whose newest wording's latest automatic weighing (NEW or REVISED) reached Helix and
     * failed, oldest failure first, told to the actors again on that basis (23 November 2026). A pain is told only when
     * its retry is due ({@link EnrichmentWorker#retryDue}: fewer than {@link EnrichmentWorker#NEW_ATTEMPTS} asks since
     * Helix last answered anything, the wait after them doubling from {@link EnrichmentWorker#NEW_RETRY_AFTER} up to a
     * day). While Helix is refusing everything ({@link HelixRefusals#now}) a single pain is told, to learn whether it
     * answers again; once it does, up to {@code refused-again-per-hour}. The actors decide as for every weighing:
     * Article 11, the ceiling, the allowance. Returns the pains told.
     */
    public List<String> refusedAgain() {
        if (refusedPerHour == 0 || !dispatcher.automaticOn()) {
            return List.of();
        }
        var refusing = refusals != null && refusals.now().isPresent();
        var since = refusals == null ? null : refusals.lastAnswered(clock.instant());
        var rows = jdbc.queryForList("""
                select p.public_id, v.version, v.classification, r.basis, r.requested_at,
                       (select count(*) from enrichment_request a where a.kind = 'PAIN_WEIGHT'
                           and a.trigger = 'AUTOMATIC' and a.input->>'painRef' = p.public_id
                           and a.input->>'painVersion' = v.version::text
                           and coalesce(a.input->>'basis', 'NEW') = r.basis and a.requested_at >= ?) as attempts,
                       (select count(*) from enrichment_request a where a.kind = 'PAIN_WEIGHT'
                           and a.trigger = 'AUTOMATIC' and a.input->>'painRef' = p.public_id
                           and a.input->>'painVersion' = v.version::text
                           and coalesce(a.input->>'basis', 'NEW') = r.basis) as asked
                  from pain p
                  join pain_version v on v.pain_id = p.id and v.state = 'PROPOSED'
                  join lateral (select coalesce(x.input->>'basis', 'NEW') as basis, x.status, x.started_at,
                                       x.requested_at
                                  from enrichment_request x
                                 where x.kind = 'PAIN_WEIGHT' and x.trigger = 'AUTOMATIC'
                                   and x.input->>'painRef' = p.public_id
                                   and x.input->>'painVersion' = v.version::text
                                 order by x.requested_at desc limit 1) r on true
                 where p.merged_into is null and p.archived_at is null and v.origin <> 'EXTERNAL_AGENT'
                   and v.version = (select max(x.version) from pain_version x where x.pain_id = p.id)
                   and r.status = 'FAILED' and r.started_at is not null and r.basis in ('NEW', 'REVISED')
                   and not exists (select 1 from enrichment_request u where u.kind = 'PAIN_WEIGHT'
                                   and u.input->>'painRef' = p.public_id and u.status in ('PENDING', 'RUNNING'))
                 order by r.requested_at, p.public_id""",
                Timestamp.from(since == null ? java.time.Instant.EPOCH : since));
        var most = refusing ? 1 : refusedPerHour;
        var now = clock.instant();
        var told = new ArrayList<String>();
        for (var row : rows) {
            if (told.size() >= most) {
                break;
            }
            try {
                if (!properties.admits(Classification.valueOf(String.valueOf(row.get("classification"))))) {
                    continue;
                }
            } catch (IllegalArgumentException unknown) {
                continue;
            }
            var asked = ((Timestamp) row.get("requested_at")).toInstant();
            if (!EnrichmentWorker.retryDue(asked, ((Number) row.get("attempts")).longValue(), now)
                    || ((Number) row.get("asked")).longValue() >= EnrichmentWorker.NEW_ATTEMPTS_EVER) {
                continue;
            }
            var ref = String.valueOf(row.get("public_id"));
            dispatcher.painWeight(ref, ((Number) row.get("version")).longValue(), String.valueOf(row.get("basis")));
            told.add(ref);
        }
        return told;
    }

    /** At most this many reworded pains are caught up an hour (24 November 2026). */
    private int rewordedPerHour = 10;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRewordedPerHour(@Value("${edrak.enrichment.reworded-per-hour:10}") int rewordedPerHour) {
        this.rewordedPerHour = Math.max(0, rewordedPerHour);
    }

    /**
     * The live pending pains whose newest wording was never asked about, though Helix answered on an earlier wording of
     * them, oldest wording first, told to the actors as REVISED (24 November 2026). A rewording is weighed as it is
     * made ({@link AutomaticEnrichment#onPainReworded}); this finds those made before that, or whose ask was lost to a
     * restart. Passed over: a pain an outside agent proposed, one any version of which stands confirmed, one above the
     * ceiling, one being weighed, and every one while Helix is refusing everything ({@link #refusedAgain} probes it
     * then). Once asked, the newest wording has an ask on record and is never caught up again: if it fails,
     * {@link #refusedAgain} asks it again. The actors decide as for every weighing. Returns the pains told.
     */
    public List<String> rewordedCatchUp() {
        if (rewordedPerHour == 0 || !dispatcher.automaticOn()
                || (refusals != null && refusals.now().isPresent())) {
            return List.of();
        }
        var rows = jdbc.queryForList("""
                select p.public_id, v.version, v.classification from pain p
                  join pain_version v on v.pain_id = p.id and v.state = 'PROPOSED'
                 where p.merged_into is null and p.archived_at is null and v.origin <> 'EXTERNAL_AGENT'
                   and v.version = (select max(x.version) from pain_version x where x.pain_id = p.id)
                   and not exists (select 1 from pain_version c where c.pain_id = p.id and c.state = 'CONFIRMED')
                   and exists (select 1 from enrichment_request a where a.kind = 'PAIN_WEIGHT'
                               and a.status = 'ANSWERED' and a.input->>'painRef' = p.public_id
                               and a.input->>'painVersion' <> v.version::text)
                   and not exists (select 1 from enrichment_request r where r.kind = 'PAIN_WEIGHT'
                                   and r.input->>'painRef' = p.public_id
                                   and (r.status in ('PENDING', 'RUNNING')
                                        or r.input->>'painVersion' = v.version::text))
                 order by v.proposed_at nulls last, p.public_id""");
        var told = new ArrayList<String>();
        for (var row : rows) {
            if (told.size() >= rewordedPerHour) {
                break;
            }
            try {
                if (!properties.admits(Classification.valueOf(String.valueOf(row.get("classification"))))) {
                    continue;
                }
            } catch (IllegalArgumentException unknown) {
                continue;
            }
            var ref = String.valueOf(row.get("public_id"));
            dispatcher.painWeight(ref, ((Number) row.get("version")).longValue(), WeighBasis.REVISED);
            told.add(ref);
        }
        return told;
    }

    /**
     * The oldest confirmed live pains never weighed with the world view, at most {@code catch-up-per-hour}, told to
     * the actors as CATCHUP. Passed over: a pain an outside agent proposed, one above the ceiling, one being weighed or
     * waiting to be, one whose version was caught up already, and an expert's pain the confirmed Article 11 does not
     * let go. A version whose catch-up failed (Helix did not answer, a restart, held back) is asked again once its
     * every attempt failed and the newest is a day old ({@link EnrichmentWorker#PAIN_WEIGHT_DAY}): as a retry naming
     * it, within the same hourly share. Returns the pains told.
     */
    public List<String> catchUp() {
        if (perHour == 0 || !dispatcher.automaticOn()) {
            return List.of();
        }
        var since = Timestamp.from(clock.instant().minus(EnrichmentWorker.PAIN_WEIGHT_DAY));
        var rows = jdbc.queryForList("""
                select p.public_id, v.version, v.classification from pain p
                join pain_version v on v.pain_id = p.id and v.state = 'CONFIRMED'
                where p.merged_into is null and p.archived_at is null and v.origin <> 'EXTERNAL_AGENT'
                  and v.version = (select max(x.version) from pain_version x where x.pain_id = p.id
                                   and x.state = 'CONFIRMED')
                  and not exists (select 1 from enrichment_request r where r.kind = 'PAIN_WEIGHT'
                                  and r.input->>'painRef' = p.public_id
                                  and (r.status in ('PENDING', 'RUNNING')
                                       or (r.status = 'ANSWERED' and r.input->>'world' = 'true')
                                       or (r.trigger = 'AUTOMATIC' and r.input->>'basis' = 'CATCHUP'
                                           and r.input->>'painVersion' = v.version::text
                                           and (r.status <> 'FAILED' or r.requested_at >= ?))
                                       or (r.status = 'FAILED' and r.failure = ? and r.requested_at >= ?
                                           and not exists (select 1 from enrichment_request x
                                                           where x.retry_of = r.id))))
                order by v.validated_at nulls last, p.public_id""", since, EnrichmentWorker.LIMIT_REACHED, since);
        var candidates = new ArrayList<String>();
        var versions = new java.util.HashMap<String, Long>();
        for (var row : rows) {
            try {
                if (!properties.admits(Classification.valueOf(String.valueOf(row.get("classification"))))) {
                    continue;
                }
            } catch (IllegalArgumentException unknown) {
                continue;
            }
            var ref = String.valueOf(row.get("public_id"));
            candidates.add(ref);
            versions.put(ref, ((Number) row.get("version")).longValue());
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        var may = disclosure.mayGoConfirmed(candidates);
        var told = new ArrayList<String>();
        for (var ref : candidates) {
            if (told.size() >= perHour) {
                break;
            }
            if (may.contains(ref)) {
                dispatcher.painWeight(ref, versions.get(ref), WeighBasis.CATCHUP);
                told.add(ref);
            }
        }
        return told;
    }

    /**
     * A person was heard with a pain (ADR-072), and that is committed: when the people who met it at least doubled
     * and grew by three or more since it was last weighed, or reached the customers a candidate needs, its confirmed
     * version is weighed again. A pain never weighed is left to its confirmation and the catch-up.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onObserved(PainObservations.Observed observed) {
        if (observed.painRef() == null || !dispatcher.automaticOn()) {
            return;
        }
        try {
            demand(observed.painRef());
        } catch (RuntimeException failed) {
            log.warn("{}: whether more people call for weighing it again was not decided: {}", observed.painRef(),
                    failed.getMessage());
        }
    }

    /**
     * Tells the actors to weigh {@code painRef} on demand when it is due; returns the basis told, or null. A pain last
     * weighed before V133 has no people on record to measure against: it is not weighed on demand (reading it as none
     * would re-weigh every such pain at its next three people at once), and is left to the catch-up, which weighs it
     * with the world view and records its people.
     */
    public String demand(String painRef) {
        var last = requests.peopleWhenLastWeighed(painRef);
        if (last.isEmpty() || last.getFirst() == null || last.getFirst().isBlank()) {
            return null;
        }
        int then;
        try {
            then = Integer.parseInt(last.getFirst().strip());
        } catch (NumberFormatException unreadable) {
            return null;
        }
        var now = observations.peopleOf(painRef);
        if (!WeighBasis.demandDue(then, now, thresholds.minCustomers())) {
            return null;
        }
        var version = jdbc.queryForList("""
                select v.version from pain p join pain_version v on v.pain_id = p.id and v.state = 'CONFIRMED'
                where p.public_id = ? and p.merged_into is null and p.archived_at is null
                order by v.version desc limit 1""", Long.class, painRef);
        if (version.isEmpty()) {
            return null;
        }
        var basis = WeighBasis.demand(now);
        dispatcher.painWeight(painRef, version.getFirst(), basis);
        return basis;
    }
}
