package com.isc.edrak.session.nextmove;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * The experiences a conversation proposed that no decision explains yet (ADR-012 amendment 1, 1 November 2026).
 *
 * <p>The critic's "Explain and Preserve Trust" check asks for a confirmed decision behind an experience's composition.
 * A version just proposed cannot have one, and SES-00001239 and SES-00001240 were each handed the violation seconds
 * after proposing — a concern Nawaar could neither revise nor escalate. The one who can say why the experience should
 * work as it does is the person in the conversation, while they are still there. So EdrakQi asks: an experience this
 * conversation proposed, whose live version (proposed or confirmed) has no decision about it, proposed or confirmed,
 * is one to ask the person about. Once a decision about it is recorded, it is not asked again.
 *
 * <p>Read here, once, for the next move ({@code EXPLAIN_REASONING}) and for the console chat alike. Two indexed reads.
 */
@Component
public class UnexplainedExperiences {

    /** One experience to ask about: its live version's own words, which make the question concrete. */
    public record Unexplained(String publicId, String code, long version, String state, String name, String intent,
                              String trigger, List<String> domainCodes) {
    }

    private final JdbcTemplate jdbc;

    public UnexplainedExperiences(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The experiences {@code sessionPublicId} proposed — as its tool calls recorded them — and {@code alsoRefs} (what a
     * console chat noted it produced), newest first, that nothing explains yet. Empty when none.
     */
    public List<Unexplained> of(String sessionPublicId, Collection<String> alsoRefs) {
        var refs = new LinkedHashSet<String>();
        if (sessionPublicId != null) {
            refs.addAll(jdbc.queryForList("""
                    select result_public_id from tool_invocation
                    where session_public_id = ? and tool_name = 'edrak.propose_experience'
                      and result_public_id like 'EXP-%'
                    order by invoked_at desc""", String.class, sessionPublicId));
        }
        if (alsoRefs != null) {
            alsoRefs.stream().filter(r -> r != null && r.startsWith("EXP-")).forEach(refs::add);
        }
        if (refs.isEmpty()) {
            return List.of();
        }
        var order = new ArrayList<>(refs);
        var found = jdbc.query("""
                select e.public_id, e.code, v.version, v.state, v.name, v.intent, v.trigger_description, v.domain_codes
                from experience e join experience_version v on v.experience_id = e.id
                where e.public_id = any(?)
                  and v.state in ('PROPOSED', 'CONFIRMED')
                  and v.version = (select max(w.version) from experience_version w
                                   where w.experience_id = e.id and w.state in ('PROPOSED', 'CONFIRMED'))
                  and not exists (select 1 from decision_record d
                                  where d.experience_id = e.id and d.state in ('PROPOSED', 'CONFIRMED'))""",
                (rs, n) -> new Unexplained(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), strings(rs.getArray(8))),
                (Object) order.toArray(String[]::new));
        return found.stream().sorted(java.util.Comparator.comparingInt(u -> order.indexOf(u.publicId()))).toList();
    }

    private static List<String> strings(Array array) throws java.sql.SQLException {
        if (array == null) {
            return List.of();
        }
        var values = (Object[]) array.getArray();
        var out = new ArrayList<String>(values.length);
        for (var v : values) {
            if (v != null) {
                out.add(String.valueOf(v));
            }
        }
        return List.copyOf(out);
    }
}
