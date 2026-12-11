package com.isc.edrak.pain.revelation;

import com.isc.edrak.enrichment.EnrichmentDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * EdrakQi goes after the pain of every experience held for having none (the owner, 11 December 2026: "EdrakQi works
 * intensively with all agents to reach the core pain", and "build the follow-up to find the held experiences'
 * pains").
 *
 * <p>Each sweep, for each live experience with no live pain on the record:
 * <ul>
 *   <li><b>Nawaar and Labeeb are asked.</b> Each is sent a pain revelation request ({@code PRR-}, occasion
 *       {@code NO_PAIN}) in its newest session that is not closing or closed and acts in one of the experience's
 *       areas, at most {@code per-session-per-day} asks to one session. Nawaar asks the domain's experts, Labeeb the
 *       people who meet the experience. Either answers with {@code edrak.propose_pain}, {@code answersRequest} and the
 *       person's words; the pain is placed in the experience, which lifts the hold. An agent with no session in the
 *       area is asked on a later sweep, once it has one.</li>
 *   <li><b>Helix is asked</b> for experiences like it and the pains met in them, when it has suggested no pain about
 *       this one yet (its automatic ask; once per experience version, under its own allowance). Its suggestions are
 *       named in the agents' asks as questions for the person, never as the answer.</li>
 *   <li><b>EdrakQi insists.</b> An ask that lapsed unanswered is made again after {@code reask-after}. Open asks
 *       about an experience whose pain is found another way are SETTLED.</li>
 * </ul>
 * {@code edrak.experience.pain-first.ask-held} (default true).
 */
@Component
public class HeldExperiencePains {

    private static final Logger log = LoggerFactory.getLogger(HeldExperiencePains.class);


    static final String HELD = """
            select e.id, e.public_id, v.version, v.classification, v.domain_codes
            from experience e
            join lateral (select version, classification, domain_codes from experience_version
                          where experience_id = e.id and state in ('PROPOSED', 'CONFIRMED')
                          order by version desc limit 1) v on true
            where not exists (select 1 from pain_relationship r where r.experience_id = e.id
                              and r.state in ('PROPOSED', 'CONFIRMED'))
            order by e.public_id""";

    private final JdbcTemplate jdbc;
    private final PainRevelations revelations;
    private final ObjectProvider<EnrichmentDispatcher> helix;
    private final Clock clock;
    private final boolean enabled;
    private final int perSessionPerDay;
    private final Duration reaskAfter;
    /** The agents asked, each with the class its sessions are held under: Nawaar and Labeeb. */
    private final List<String[]> agents;

    public HeldExperiencePains(JdbcTemplate jdbc, PainRevelations revelations,
                               ObjectProvider<EnrichmentDispatcher> helix, Clock clock,
                               @Value("${edrak.experience.pain-first.ask-held:true}") boolean enabled,
                               @Value("${edrak.experience.pain-first.asks-per-session-per-day:3}") int perSessionPerDay,
                               @Value("${edrak.experience.pain-first.reask-after:P7D}") Duration reaskAfter,
                               @Value("${edrak.experience.pain-first.ask-agents:nawaar:BUSINESS_AGENT,labeeb:ENTERPRISE_AGENT}")
                               List<String> agents) {
        this.jdbc = jdbc;
        this.revelations = revelations;
        this.helix = helix;
        this.clock = clock;
        this.enabled = enabled;
        this.perSessionPerDay = Math.max(1, perSessionPerDay);
        this.reaskAfter = reaskAfter;
        this.agents = agents.stream().map(String::strip).filter(a -> a.contains(":"))
                .map(a -> new String[]{a.substring(0, a.indexOf(':')).strip(), a.substring(a.indexOf(':') + 1).strip()})
                .toList();
    }

    /** What one sweep did. */
    public record Swept(int held, List<String> asked, int helixAsked, int settled) {
    }

    @Scheduled(fixedDelayString = "${edrak.experience.pain-first.ask-every:PT1H}",
            initialDelayString = "${edrak.experience.pain-first.ask-initial-delay:PT5M}")
    void scheduled() {
        if (!enabled) {
            return;
        }
        try {
            var swept = sweep();
            if (!swept.asked().isEmpty() || swept.helixAsked() > 0 || swept.settled() > 0) {
                log.info("Held experiences: {} held; asked {}; Helix asked about {}; {} ask(s) settled.",
                        swept.held(), swept.asked(), swept.helixAsked(), swept.settled());
            }
        } catch (RuntimeException failure) {
            log.warn("The held experiences' pains were not asked for: {}", failure.getMessage());
        }
    }

    /** One sweep: settle what was found, then ask for what is still missing. */
    public Swept sweep() {
        var settled = revelations.settleFound();
        var held = jdbc.queryForList(HELD);
        var asked = new ArrayList<String>();
        var helixAsked = 0;
        for (var row : held) {
            var experienceId = (UUID) row.get("id");
            var ref = (String) row.get("public_id");
            var version = ((Number) row.get("version")).longValue();
            var classification = (String) row.get("classification");
            var areas = areas(row.get("domain_codes"));
            for (var agent : agents) {
                if (recentlyAsked(experienceId, agent[0])) {
                    continue;
                }
                var session = sessionFor(agent[0], areas);
                if (session == null) {
                    continue;
                }
                try {
                    var opened = revelations.openForHeld(experienceId, ref, version, classification, agent[0],
                            agent[1], session);
                    if (opened != null) {
                        asked.add(opened + " " + agent[0] + " " + ref);
                    }
                } catch (RuntimeException failure) {
                    log.warn("{}: {} was not asked for its pain: {}", ref, agent[0], failure.getMessage());
                }
            }
            if (helixSuggestedNoPain(ref)) {
                var dispatcher = helix.getIfAvailable();
                if (dispatcher != null) {
                    dispatcher.automatic(experienceId, version);
                    helixAsked++;
                }
            }
        }
        return new Swept(held.size(), List.copyOf(asked), helixAsked, settled);
    }

    /** Open now, answered, or lapsed less than {@code reask-after} ago: not asked again yet. */
    private boolean recentlyAsked(UUID experienceId, String agent) {
        var n = jdbc.queryForObject("""
                select count(*) from pain_revelation_request where experience_id = ? and agent_id = ?
                  and occasion = 'NO_PAIN'
                  and (state = 'OPEN' or (state = 'LAPSED' and lapsed_at > ?))""", Long.class, experienceId, agent,
                Timestamp.from(clock.instant().minus(reaskAfter)));
        return n != null && n > 0;
    }

    /** The agent's newest session not closing or closed that acts in one of the areas and has room today. */
    private String sessionFor(String agent, String[] areas) {
        if (areas.length == 0) {
            return null;
        }
        var rows = jdbc.query("""
                select s.public_id from agent_session s
                where s.agent_id = ? and s.state not in ('CLOSING', 'CLOSED') and s.discarded_at is null
                  and s.domain_scope::text[] && ?::text[]
                  and (select count(*) from pain_revelation_request r where r.session_public_id = s.public_id
                       and r.occasion = 'NO_PAIN' and r.requested_at > ?) < ?
                order by s.opened_at desc limit 1""", (rs, i) -> rs.getString(1), agent, areas,
                Timestamp.from(clock.instant().minus(Duration.ofDays(1))), perSessionPerDay);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private boolean helixSuggestedNoPain(String experienceRef) {
        var n = jdbc.queryForObject("select count(*) from helix_suggestion where experience_ref = ? and kind = 'PAIN'",
                Long.class, experienceRef);
        return n == null || n == 0;
    }

    private static String[] areas(Object value) {
        try {
            if (value instanceof java.sql.Array array) {
                return (String[]) array.getArray();
            }
        } catch (java.sql.SQLException unreadable) {
            return new String[0];
        }
        return value instanceof String[] s ? s : new String[0];
    }
}
