package com.isc.edrak.composition;

import com.isc.edrak.experience.PainFirst;
import com.isc.edrak.pain.PainOrigin;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.pain.PainRelationType;
import com.isc.edrak.pain.ProposePainRelationshipCommand;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Links each composed experience to the core pain it was composed from, where the composition left it unlinked.
 *
 * <p>Until 11 December 2026 the composer tied only the pains a model placed on a journey step, so an experience
 * composed before it had a journey had no pain on the record, not even its core pain: 14 live on production. Each is
 * linked {@link PainRelationType#REMOVES}, origin {@code COMPOSITION} with its {@code CPS-}, exactly as the composer
 * now links it. Idempotent, on every start: a pair already joined by a live link is left alone, and a pain or an
 * experience no longer live is not linked. {@code edrak.experience.pain-first.link-composed} (default true).
 */
@Component
public class ComposedPainLinks {

    private static final Logger log = LoggerFactory.getLogger(ComposedPainLinks.class);

    static final String UNLINKED = """
            select distinct on (c.experience_ref, c.core_pain_ref) c.experience_ref, c.core_pain_ref, c.public_id
            from experience_composition c
            join experience e on e.public_id = c.experience_ref
            join pain p on p.public_id = c.core_pain_ref
            where c.state = 'COMPOSED'
              and p.archived_at is null and p.merged_into is null
              and exists (select 1 from pain_version pv where pv.pain_id = p.id and pv.state in ('PROPOSED', 'CONFIRMED'))
              and exists (select 1 from experience_version ev where ev.experience_id = e.id
                          and ev.state in ('PROPOSED', 'CONFIRMED'))
              and not exists (select 1 from pain_relationship r where r.pain_id = p.id and r.experience_id = e.id
                              and r.relation_type = 'REMOVES' and r.state in ('PROPOSED', 'CONFIRMED'))
            order by c.experience_ref, c.core_pain_ref, c.composed_at desc""";

    private final JdbcTemplate jdbc;
    private final ObjectProvider<PainRegister> pains;
    private final ObjectProvider<PainFirst> painFirst;
    private final boolean enabled;

    public ComposedPainLinks(JdbcTemplate jdbc, ObjectProvider<PainRegister> pains, ObjectProvider<PainFirst> painFirst,
                             @Value("${edrak.experience.pain-first.link-composed:true}") boolean enabled) {
        this.jdbc = jdbc;
        this.pains = pains;
        this.painFirst = painFirst;
        this.enabled = enabled;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        if (enabled) {
            link();
        }
    }

    /** Links what is unlinked; the number linked. */
    public int link() {
        var register = pains.getIfAvailable();
        var first = painFirst.getIfAvailable();
        if (register == null || first == null) {
            return 0;
        }
        var caller = CallerIdentity.system(KernelComposer.COMPOSED_BY);
        var linked = 0;
        for (var row : jdbc.queryForList(UNLINKED)) {
            var experience = (String) row.get("experience_ref");
            var pain = (String) row.get("core_pain_ref");
            var composition = (String) row.get("public_id");
            try {
                register.proposeRelationship(new ProposePainRelationshipCommand(PainRelationType.REMOVES, pain,
                        experience, first.quote(pain), null, List.of(), PainOrigin.COMPOSITION, composition), caller);
                linked++;
                log.info("{} linked to its core pain {} ({})", experience, pain, composition);
            } catch (RuntimeException failure) {
                log.warn("{} was not linked to its core pain {} ({}): {}", experience, pain, composition,
                        failure.getMessage());
            }
        }
        return linked;
    }
}
