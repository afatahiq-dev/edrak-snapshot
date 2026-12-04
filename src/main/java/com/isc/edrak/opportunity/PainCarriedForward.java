package com.isc.edrak.opportunity;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.negotiation.CandidateComposed;
import com.isc.edrak.negotiation.CandidateComposer;
import com.isc.edrak.negotiation.ComposeOnCandidate;
import com.isc.edrak.pain.PainObservations;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * EdrakQi carries a confirmed pain forward (ADR-076): "EdrakQi manufactures experiences from core pain". A pain a
 * person confirmed, with demand, that no experience is related to, never met the candidate rule — the rule is about
 * a demanded <em>experience</em> (ADR-057) and an opportunity rests on one. Left there, the pain waited forever.
 *
 * <p>So, after each evaluation of the candidate rule, EdrakQi looks for such pains and composes a <b>new</b>
 * candidate experience from each: the composer's draft with no experience ({@code experienceRef} null), published
 * as {@link CandidateComposed} with no opportunity, on which the negotiation opens as it does for a candidate. What
 * the agents agree to is proposed as a new experience, which a person confirms (ADR-004). Nothing here confirms
 * anything.
 *
 * <p>A pain is carried forward when all of these hold, counted from the record:
 * <ul>
 *   <li>it is live (not merged, not archived) and has a confirmed version, confirmed at least
 *       {@code EDRAK_OPPORTUNITY_PAIN_SETTLE} ago — the time the people and the agents have to relate it to an
 *       experience it is already felt in, which is the better path;</li>
 *   <li>no experience is related to it (no {@code pain_relationship} proposed or confirmed);</li>
 *   <li>it has demand, by the thresholds the candidate rule uses and unchanged: at least
 *       {@code EDRAK_OPPORTUNITY_MIN_CUSTOMERS} distinct persons Labeeb observed with it (ADR-072, a merged pain's
 *       observations on its survivor), or at least {@code EDRAK_OPPORTUNITY_MIN_EXPERTS} experts in as many sealed
 *       sessions (directed, or a business agent's MCP relationship) whose words the seal bound to its proposal;</li>
 *   <li>EdrakQi has not carried it forward before, and no negotiation was ever opened on it: once per pain, so an
 *       expired, withdrawn or agreed negotiation is not composed again every hour.</li>
 * </ul>
 * The challenge check of the candidate rule is not asked of a pain alone: a challenge is filed against an
 * experience, and there is none yet. The draft names every facet nothing fills ({@code missingFacets}), and the
 * negotiation is where they are taken up.
 *
 * <p>At most {@code EDRAK_OPPORTUNITY_SWEEP_CAP} pains per run, the core pain first (ADR-088: Helix core, Helix
 * importance, distinct people, then id — {@link com.isc.edrak.pain.CorePain}), no longer the oldest confirmation
 * first; the rest wait for the next. The draft says why its pain was taken, Helix's weight cited as its advice. Runs on the evaluator's actor, never on a person's, an agent's or a directive's path, and a pain that cannot
 * be composed is logged and left for the next run.
 */
@Component
public class PainCarriedForward {

    private static final Logger log = LoggerFactory.getLogger(PainCarriedForward.class);

    static final String OBJECT = "PAIN";
    /** The audit row that says EdrakQi carried a pain forward: what makes it once per pain. */
    static final String ACTION = "PAIN_CARRIED_FORWARD";

    private final JdbcTemplate jdbc;
    private final CandidateComposer composer;
    private final ApplicationEventPublisher events;
    private final AuditService audit;
    private final OpportunityProperties thresholds;
    private final OpportunitySweepProperties sweep;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final com.isc.edrak.pain.CorePain corePain;

    public PainCarriedForward(JdbcTemplate jdbc, CandidateComposer composer, ApplicationEventPublisher events,
                              AuditService audit, OpportunityProperties thresholds, OpportunitySweepProperties sweep,
                              Clock clock, PlatformTransactionManager transactions, com.isc.edrak.pain.CorePain corePain) {
        this.corePain = corePain;
        this.jdbc = jdbc;
        this.composer = composer;
        this.events = events;
        this.audit = audit;
        this.thresholds = thresholds;
        this.sweep = sweep;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
        // The draft is published in a transaction of our own, so the negotiation opens when ours commits.
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** A pain ready to be carried forward, and the demand that made it so. */
    public record Ready(UUID painId, String painRef, int customers, int experts, int sessions) {

        Map<String, Object> demand() {
            var out = new LinkedHashMap<String, Object>();
            out.put("customers", customers);
            out.put("experts", experts);
            out.put("sessions", sessions);
            return out;
        }
    }

    /** How many ready pains, oldest confirmation first, one run weighs to find the core pains among them. */
    static final int WEIGHED_PER_CAP = 20;

    /**
     * The pains ready to be carried forward now, the core pain first (ADR-088), at most the cap. Read only.
     */
    public List<Ready> ready() {
        var all = readyByConfirmation(Math.max(sweep.cap(), sweep.cap() * WEIGHED_PER_CAP));
        var order = corePain.ordered(all.stream().map(Ready::painRef).toList());
        return all.stream().sorted(java.util.Comparator.comparingInt(r -> order.indexOf(r.painRef())))
                .limit(sweep.cap()).toList();
    }

    /** The pains ready to be carried forward, oldest confirmation first, at most {@code most}. */
    private List<Ready> readyByConfirmation(int most) {
        var settledBefore = Timestamp.from(clock.instant().minus(sweep.settle()));
        return jdbc.query(PainObservations.SURVIVORS + """
                , customers as (
                    -- Persons, never sessions: a key that names only its session counts as nobody (the
                    -- manufacturing audit of 25 October 2026, finding 11); and never a test run (ADR-082).
                    select s.id as pain_id, count(distinct o.person_key) as persons
                    from chain c join pain s on s.id = c.pain_id and s.merged_into is null
                    join pain_observation o on o.pain_id = c.origin_id
                    where o.agent_class in ('ENTERPRISE_AGENT', 'HUMAN_MEDIATED_AGENT')
                      and o.person_key_source <> 'SESSION'
                      and not exists (select 1 from agent_session a where a.public_id = o.session_public_id
                                      and a.test_run_at is not null)
                    group by s.id
                ), experts as (
                    -- Experts in sealed directed sessions, and (line-gap-nawaar) in a business agent's sealed MCP
                    -- relationship whose seal bound an expert's words to the pain, as DemandLedger counts them.
                    select x.pain_id, count(distinct x.expert) as experts, count(distinct x.session) as sessions
                    from (
                        select p.id as pain_id,
                               edrak_expert_person(d.session_public_id, d.expert_key, r.person_key) as expert,
                               d.session_public_id as session
                        from object_source_ref r join source_fragment f on f.id = r.source_fragment_id
                        join agent_session a on a.sealed_artifact_id = f.source_artifact_id and a.test_run_at is null
                        join directed_session d on d.session_public_id = a.public_id and d.state = 'SEALED'
                        join pain p on p.public_id = r.object_public_id
                        where r.object_type = 'PAIN_VERSION'
                        union all
                        select p.id, edrak_expert_person(a.public_id, null, r.person_key),
                               a.public_id
                        from object_source_ref r join source_fragment f on f.id = r.source_fragment_id
                        join agent_session a on a.sealed_artifact_id = f.source_artifact_id
                             and a.agent_class = 'BUSINESS_AGENT' and a.test_run_at is null
                             and not exists (select 1 from directed_session d where d.session_id = a.id)
                        join pain p on p.public_id = r.object_public_id
                        where r.object_type = 'PAIN_VERSION'
                    ) x
                    group by x.pain_id
                )
                select p.id, p.public_id, coalesce(cu.persons, 0) as customers, coalesce(ex.experts, 0) as experts,
                       coalesce(ex.sessions, 0) as sessions, min(pv.validated_at) as confirmed_at
                from pain p
                join pain_version pv on pv.pain_id = p.id and pv.state = 'CONFIRMED'
                left join customers cu on cu.pain_id = p.id
                left join experts ex on ex.pain_id = p.id
                where p.merged_into is null and p.archived_at is null
                  and pv.validated_at <= ?
                  and not exists (select 1 from pain_relationship pr where pr.pain_id = p.id
                                  and pr.state in ('PROPOSED', 'CONFIRMED'))
                  and not exists (select 1 from negotiation n where n.pain_ref = p.public_id)
                  and not exists (select 1 from audit_event ae where ae.object_type = ? and ae.object_id = p.id
                                  and ae.action = ?)
                  and (coalesce(cu.persons, 0) >= ?
                       or (coalesce(ex.experts, 0) >= ? and coalesce(ex.sessions, 0) >= ?))
                group by p.id, p.public_id, cu.persons, ex.experts, ex.sessions
                order by confirmed_at, p.public_id
                limit ?
                """, (rs, i) -> new Ready((UUID) rs.getObject("id"), rs.getString("public_id"), rs.getInt("customers"),
                rs.getInt("experts"), rs.getInt("sessions")), settledBefore, OBJECT, ACTION,
                thresholds.minCustomers(), thresholds.minExperts(), thresholds.minExperts(), most);
    }

    /** Composes a new candidate experience for each ready pain; returns the pains carried forward. */
    public List<String> carry() {
        var carried = new ArrayList<String>();
        for (var pain : ready()) {
            try {
                if (carry(pain)) {
                    carried.add(pain.painRef());
                }
            } catch (RuntimeException failed) {
                log.warn("EdrakQi could not carry {} forward: {}", pain.painRef(), failed.getMessage());
            }
        }
        return carried;
    }

    private boolean carry(Ready pain) {
        var caller = CallerIdentity.system(ComposeOnCandidate.COMPOSED_BY);
        com.isc.edrak.negotiation.CandidateDraft draft;
        var core = corePain.choose(List.of(pain.painRef()));
        if (core != null && core.painRef() == null) {
            // Contested, with exclusion on (ADR-095 §6.3): nothing is composed from it until a person answers.
            log.info("{} has demand and no experience, and is not composed from: {}", pain.painRef(), core.why());
            return false;
        }
        try {
            draft = composer.compose(pain.painRef(), null, caller).withCorePain(core);
        } catch (RefusedException | com.isc.edrak.pain.PainNotFoundException notComposable) {
            log.info("{} has demand and no experience, and EdrakQi cannot compose from it: {}", pain.painRef(),
                    notComposable.getMessage());
            return false;
        }
        var composed = new CandidateComposed(draft, null, ComposeOnCandidate.COMPOSED_BY);
        tx.executeWithoutResult(status -> {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("demand", pain.demand());
            detail.put("missingFacets", draft.missingFacets());
            if (draft.corePain() != null) {
                detail.put("corePain", draft.corePain().why());
            }
            detail.put("because", "a confirmed pain with demand and no experience: EdrakQi composes a new candidate "
                    + "experience from it (ADR-076)");
            audit.recordAllowed(caller, ACTION, OBJECT, pain.painId(), pain.painRef(), null, detail);
            events.publishEvent(composed);
        });
        log.info("{} has demand and no experience: EdrakQi composed a new candidate experience ({} customer(s), {} "
                + "expert(s); {} facet(s) missing).", pain.painRef(), pain.customers(), pain.experts(),
                draft.missingFacets().size());
        return true;
    }
}
