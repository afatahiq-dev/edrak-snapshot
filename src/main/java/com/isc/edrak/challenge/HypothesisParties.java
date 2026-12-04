package com.isc.edrak.challenge;

import com.isc.edrak.session.attribution.SessionAttribution;
import com.isc.edrak.session.attribution.SessionAttributions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Who has a stake in a pain hypothesis, and so is not an independent source of evidence about it (ADR-103 part E,
 * audit A-10; goal §5.6 "no self-confirmation"). Read-only, from what the record already holds:
 * <ul>
 *   <li>the <b>proposer</b> of a pain version ({@code pain_version.proposed_by}) and of the pain itself
 *       ({@code pain.created_by});</li>
 *   <li>the person whose <b>testimony</b> the version records: the expert a business agent's session is attributed to
 *       (ADR-097, {@link SessionAttributions}; the version's {@code origin_ref} session, and a revision's
 *       {@code pain_version_cause.session_public_id}), and the human a session acts for
 *       ({@code acting_for_type = HUMAN}).</li>
 * </ul>
 * An agent or system identity among them is harmless: it never validates a stance. Nothing here is a judgement: it is
 * who said it, as the record says.
 */
@Component
public class HypothesisParties {

    private static final Logger log = LoggerFactory.getLogger(HypothesisParties.class);

    private final JdbcTemplate jdbc;
    private final ObjectProvider<SessionAttributions> attributions;

    public HypothesisParties(JdbcTemplate jdbc, ObjectProvider<SessionAttributions> attributions) {
        this.jdbc = jdbc;
        this.attributions = attributions;
    }

    /** Everyone with a stake in any version of the pain: what ESTABLISHED may not rest on. */
    public Set<String> ofPain(String painRef) {
        return parties(painRef, null);
    }

    /** Who proposed this version of the pain, or whose testimony it records: who may not judge evidence toward it. */
    public Set<String> ofVersion(String painRef, long version) {
        return parties(painRef, version);
    }

    private Set<String> parties(String painRef, Long version) {
        var out = new LinkedHashSet<String>();
        if (painRef == null || painRef.isBlank()) {
            return out;
        }
        var pain = painRef.strip();
        if (version == null) {
            out.addAll(jdbc.queryForList("select created_by from pain where public_id = ?", String.class, pain));
        }
        var sessions = new LinkedHashSet<String>();
        jdbc.query("""
                        select v.proposed_by, v.origin_ref, c.session_public_id from pain p
                          join pain_version v on v.pain_id = p.id
                          left join pain_version_cause c on c.pain_version_id = v.id
                         where p.public_id = ? and (?::bigint is null or v.version = ?)""",
                rs -> {
                    out.add(rs.getString(1));
                    if (rs.getString(2) != null && rs.getString(2).startsWith("SES-")) {
                        sessions.add(rs.getString(2));
                    }
                    if (rs.getString(3) != null) {
                        sessions.add(rs.getString(3));
                    }
                }, pain, version, version);
        out.addAll(testimonyOf(sessions));
        out.removeIf(p -> p == null || p.isBlank());
        return Set.copyOf(out);
    }

    /** The people whose testimony these sessions are: an attributed expert (ADR-097), or the human a session acts for. */
    private Set<String> testimonyOf(Collection<String> sessions) {
        var out = new LinkedHashSet<String>();
        if (sessions.isEmpty()) {
            return out;
        }
        out.addAll(jdbc.queryForList("""
                        select acting_for_id from agent_session where public_id = any(?) and acting_for_type = 'HUMAN'
                           and acting_for_id is not null""", String.class,
                (Object) sessions.toArray(String[]::new)));
        var source = attributions.getIfAvailable();
        if (source != null) {
            try {
                source.of(List.copyOf(sessions)).values().stream()
                        .filter(a -> SessionAttribution.EXPERT.equals(a.status()) && a.personSub() != null)
                        .forEach(a -> out.add(a.personSub()));
            } catch (RuntimeException unread) {
                log.warn("Whose testimony {} records was not read: {}", sessions, unread.getMessage());
            }
        }
        return out;
    }
}
