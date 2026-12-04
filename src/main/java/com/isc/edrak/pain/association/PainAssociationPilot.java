package com.isc.edrak.pain.association;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * A bounded association pilot (architects' directive of 11 November 2026, priority 1: "pain association pilot on
 * EXP-97", non-embedding, ruling M(c) in force). With {@code edrak.pain.association.only-experiences} set (a
 * comma-separated list of EXP- refs), only pains tied (proposed or confirmed) to those experiences are associated, on
 * a weighing and by an hourly catch-up of the ones weighed before the switch was turned on. Their candidates are not
 * bounded: a pilot pain may be associated with any live pain the scorer finds (the point is to find the related pains
 * no experience links yet). Empty, every weighed pain is associated when weighed, and there is no catch-up.
 */
@Component
public class PainAssociationPilot {

    private static final Logger log = LoggerFactory.getLogger(PainAssociationPilot.class);

    /** A live newest pain version tied to one of the scope's experiences (an empty scope covers every pain). */
    private static final String IN_SCOPE = " " + """
            p.archived_at is null and p.merged_into is null and v.state in ('PROPOSED', 'CONFIRMED')
            and v.version = (select max(x.version) from pain_version x where x.pain_id = p.id)
            and (cardinality(?::text[]) = 0 or exists (
                select 1 from pain_relationship r join experience e on e.id = r.experience_id
                where r.pain_id = p.id and r.state in ('PROPOSED', 'CONFIRMED') and e.public_id = any(?::text[])))
            """;

    private final PainAssociations associations;
    private final JdbcTemplate jdbc;
    private final String[] onlyExperiences;
    private final int catchUpMost;

    public PainAssociationPilot(PainAssociations associations, JdbcTemplate jdbc,
                                @Value("${edrak.pain.association.only-experiences:}") String onlyExperiences,
                                @Value("${edrak.pain.association.catch-up-most:50}") int catchUpMost) {
        this.associations = associations;
        this.jdbc = jdbc;
        this.onlyExperiences = onlyExperiences == null ? new String[0] : Arrays.stream(onlyExperiences.split(","))
                .map(String::strip).filter(x -> !x.isEmpty()).map(x -> x.toUpperCase(Locale.ROOT))
                .toArray(String[]::new);
        this.catchUpMost = Math.max(0, catchUpMost);
    }

    /** The experiences the pilot is limited to; empty, none (every weighed pain). */
    public List<String> onlyExperiences() {
        return List.of(onlyExperiences);
    }

    /** Whether a weighing of this pain version may be followed by associating it. */
    public boolean covers(String painRef, long version) {
        if (onlyExperiences.length == 0) {
            return true;
        }
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists (select 1 from pain p join pain_version v "
                + "on v.pain_id = p.id where p.public_id = ? and v.version = ? and " + IN_SCOPE + ")",
                Boolean.class, painRef, version, onlyExperiences, onlyExperiences));
    }

    /** One pain version to associate. */
    public record Due(String painRef, long version) {
    }

    /**
     * The pilot's live pain versions, weighed by Helix, with no association on the record from or to them; the oldest
     * weighed first, at most {@code limit}. A version the scorer found nothing for is looked at again next round
     * (writing is idempotent), which a bounded pilot can afford.
     */
    public List<Due> due(int limit) {
        return jdbc.query("""
                select p.public_id, v.version
                from pain p join pain_version v on v.pain_id = p.id
                join lateral (select min(s.created_at) as weighed from enrichment_suggestion s
                              where s.object_kind = 'PAIN_WEIGHT' and s.object_ref = p.public_id
                                and s.object_version = v.version) w on w.weighed is not null
                where """ + IN_SCOPE + """
                  and not exists (select 1 from pain_association a
                                  where (a.source_pain_ref = p.public_id and a.source_pain_version = v.version)
                                     or (a.target_pain_ref = p.public_id and a.target_pain_version = v.version))
                order by w.weighed, p.public_id
                limit ?""", (rs, n) -> new Due(rs.getString(1), rs.getLong(2)), onlyExperiences,
                onlyExperiences, limit);
    }

    /**
     * The hourly catch-up of a bounded pilot: its pains weighed before the switch, or not yet associated, are
     * associated now. Nothing without a scope or with the switch off.
     *
     * @return how many pain versions were associated (with or without a result)
     */
    @Scheduled(fixedDelayString = "${edrak.pain.association.catch-up-every:PT1H}",
            initialDelayString = "${edrak.pain.association.catch-up-initial-delay:PT7M}")
    public int catchUp() {
        if (!associations.enabled() || onlyExperiences.length == 0) {
            return 0;
        }
        var done = 0;
        var written = 0;
        try {
            for (var d : due(catchUpMost)) {
                try {
                    written += associations.associate(d.painRef(), d.version()).size();
                    done++;
                } catch (RuntimeException failure) {
                    log.warn("Associating {} v{} failed: {}", d.painRef(), d.version(), failure.getMessage());
                }
            }
        } catch (RuntimeException failure) {
            log.warn("The pilot's pains awaiting association could not be read: {}", failure.getMessage());
        }
        if (done > 0) {
            log.info("Association pilot {}: {} pain version(s) associated, {} association(s) proposed.",
                    String.join(",", onlyExperiences), done, written);
        }
        return done;
    }
}
