package com.isc.edrak.persona;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The pains a persona nobody confirmed holds back (ADR-103 amendment 1a): pains whose newest version is still PROPOSED
 * and names the code. Confirming a pain checks that every persona it names is confirmed, so each of these waits on
 * the persona — which is what a person deciding it at the console is told.
 */
@Component
public class HeldPains {

    /** How many of the held pains are named, by reference; the count is of all of them. */
    public static final int NAMED = 5;

    private final JdbcTemplate jdbc;

    public HeldPains(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The pains one persona holds back: how many, and the oldest {@value #NAMED} by reference. */
    public record Held(int count, List<String> refs) {
        public static final Held NONE = new Held(0, List.of());
    }

    /** Per code asked, what it holds back; a code holding nothing back is absent. */
    public Map<String, Held> byCode(Collection<String> codes) {
        var out = new LinkedHashMap<String, Held>();
        if (codes == null || codes.isEmpty()) {
            return out;
        }
        var refs = new LinkedHashMap<String, List<String>>();
        jdbc.query("""
                        select c.code, p.public_id
                        from pain p
                        join pain_version v on v.pain_id = p.id
                         and v.version = (select max(x.version) from pain_version x where x.pain_id = p.id)
                        cross join lateral unnest(v.persona_codes) as c(code)
                        where p.archived_at is null and p.merged_into is null and v.state = 'PROPOSED'
                          and c.code = any(?)
                        order by v.proposed_at, p.public_id""",
                rs -> {
                    refs.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
                }, (Object) codes.stream().distinct().toArray(String[]::new));
        refs.forEach((code, list) -> out.put(code, new Held(list.size(),
                List.copyOf(list.subList(0, Math.min(NAMED, list.size()))))));
        return out;
    }
}
