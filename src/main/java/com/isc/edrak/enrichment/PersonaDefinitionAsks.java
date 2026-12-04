package com.isc.edrak.enrichment;

import com.isc.edrak.pain.PersonaHeld;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;

/**
 * Helix suggests the persona a held pain names (the owner, 9 November 2026: "let Helix suggest the persona, to be
 * confirmed by Labeeb, Nawaar, or the EdrakQi console"). Since ADR-103 amendment 1 a pain Labeeb or Nawaar brought
 * that Helix weighed real and core is confirmed on that weighing — unless it names a persona nobody has confirmed. Each
 * such persona is then asked about once (PERSONA_DEFINITION), and Helix's definition is filed as a PROPOSED version of
 * it, EXTERNAL_AGENT at 0.5, for an agent or the console to confirm.
 *
 * <p>Two ways in, both a {@code tell} to the enrichment actors, which decide under the switch, the ceiling, Article 11
 * and the personas' own hourly allowance ({@code edrak.enrichment.persona-definition-per-hour}), once per persona
 * version:
 * <ul>
 *   <li>a held confirmation ({@link PersonaHeld}), heard after it commits;</li>
 *   <li>every hour, the personas named by the pains waiting the same way — an agent's pain, its newest version
 *       PROPOSED, last weighed real and core — with no CONFIRMED version: pains held before this, and asks the hour
 *       had no room for (those are not recorded, so this is how they are asked).</li>
 * </ul>
 * Off with {@code edrak.persona.helix-suggests.enabled=false}.
 */
@Component
public class PersonaDefinitionAsks {

    private static final Logger log = LoggerFactory.getLogger(PersonaDefinitionAsks.class);

    /** At most this many personas are told to the actors per catch-up; each is still decided under the allowance. */
    static final int CATCH_UP_MOST = 50;

    private final EnrichmentDispatcher dispatcher;
    private final JdbcTemplate jdbc;
    private final boolean enabled;

    public PersonaDefinitionAsks(EnrichmentDispatcher dispatcher, JdbcTemplate jdbc,
                                 @Value("${edrak.persona.helix-suggests.enabled:true}") boolean enabled) {
        this.dispatcher = dispatcher;
        this.jdbc = jdbc;
        this.enabled = enabled;
    }

    /** Whether Helix suggests held personas ({@code edrak.persona.helix-suggests.enabled}). */
    public boolean enabled() {
        return enabled;
    }

    /** A confirmation held back by an unconfirmed persona, committed: the actors decide whether to ask Helix. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onHeld(PersonaHeld held) {
        if (!enabled || held == null) {
            return;
        }
        dispatcher.personaDefinition(held.personaCode(), held.painRef(), held.painVersion());
    }

    /** One persona a waiting pain names, with the pain (the oldest) that names it. */
    record Named(String personaCode, String painRef, long painVersion) {
    }

    /**
     * The personas with no CONFIRMED version named by the pains a Helix confirmation waits on: an agent's live pain,
     * its newest version PROPOSED, whose latest weighing judged it real and core. One row per persona, with the pain
     * proposed first; at most {@code limit}.
     */
    List<Named> waiting(int limit) {
        return jdbc.query("""
                with latest as (
                    select distinct on (s.object_ref, s.object_version) s.object_ref, s.object_version, s.weight
                    from enrichment_suggestion s
                    where s.object_kind = 'PAIN_WEIGHT'
                    order by s.object_ref, s.object_version, s.created_at desc)
                select distinct on (c.code) c.code, p.public_id, v.version
                from pain p join pain_version v on v.pain_id = p.id
                join latest l on l.object_ref = p.public_id and l.object_version = v.version
                cross join lateral unnest(v.persona_codes) as c(code)
                where p.archived_at is null and p.merged_into is null
                  and v.origin = 'AGENT_CONVERSATION' and v.state = 'PROPOSED'
                  and v.version = (select max(x.version) from pain_version x where x.pain_id = p.id)
                  and (l.weight ->> 'real') = 'true' and (l.weight ->> 'core') = 'true'
                  and exists (select 1 from persona ps where ps.code = c.code)
                  and not exists (select 1 from persona ps join persona_version pv on pv.persona_id = ps.id
                                  where ps.code = c.code and pv.state = 'CONFIRMED')
                order by c.code, v.proposed_at
                limit ?""", (rs, n) -> new Named(rs.getString(1), rs.getString(2), rs.getLong(3)), limit);
    }

    /**
     * The hourly catch-up: each persona {@link #waiting} is told to the actors, who ask for those not asked about yet
     * (or whose ask failed a day ago) as far as the personas' allowance has room.
     *
     * @return how many personas were told
     */
    @Scheduled(fixedDelayString = "${edrak.persona.helix-suggests.catch-up-every:PT1H}",
            initialDelayString = "${edrak.persona.helix-suggests.catch-up-initial-delay:PT6M}")
    public int catchUp() {
        if (!enabled || !dispatcher.automaticOn()) {
            return 0;
        }
        try {
            var named = waiting(CATCH_UP_MOST);
            named.forEach(n -> dispatcher.personaDefinition(n.personaCode(), n.painRef(), n.painVersion()));
            if (!named.isEmpty()) {
                log.info("{} persona(s) named by held pains were told to the enrichment actors.", named.size());
            }
            return named.size();
        } catch (RuntimeException failure) {
            log.warn("The personas named by held pains could not be read: {}", failure.getMessage());
            return 0;
        }
    }
}
