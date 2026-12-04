package com.isc.edrak.session.area;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What EdrakQi told a conversation about the areas it declared ({@link AreaFitOnOpen#TYPE}), and whether it has
 * judged them at all. The notice on the session's log is the record of a misfit; the audit row
 * {@link #JUDGED} is the record that the areas were judged, whatever the verdict.
 */
@Component
public class AreaMisfits {

    /** Audited once the areas a session declared were judged, fitting or not. */
    public static final String JUDGED = "SESSION_AREAS_JUDGED";

    private final JdbcTemplate jdbc;

    public AreaMisfits(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean misfit(String sessionPublicId, String area) {
        return told(jdbc, sessionPublicId).containsKey(area);
    }

    /** Whether the areas this session declared were judged, on open or on a resume. */
    public boolean judged(String sessionPublicId) {
        var n = jdbc.queryForObject("select count(*) from audit_event where action = ? and object_public_id = ?",
                Long.class, JUDGED, sessionPublicId);
        return (n != null && n > 0) || !told(jdbc, sessionPublicId).isEmpty();
    }

    /**
     * Each declared area the session was told does not cover it, with the governed areas that do (in the order the
     * judge named them; empty when none does).
     */
    public static Map<String, List<String>> told(JdbcTemplate jdbc, String sessionPublicId) {
        var out = new LinkedHashMap<String, List<String>>();
        jdbc.query("select e.payload -> 'institutionalContext' -> 'knowledgeRefs' ->> 0 as ref, "
                        + "coalesce((select string_agg(f ->> 'code', ',') from jsonb_array_elements("
                        + "case when jsonb_typeof(e.payload -> 'detail' -> 'fits') = 'array' "
                        + "then e.payload -> 'detail' -> 'fits' else '[]'::jsonb end) f), '') as fits "
                        + "from agent_session_event e join agent_session s on s.id = e.session_id "
                        + "where s.public_id = ? and e.event_type = 'INTERVENTION' and e.payload ->> 'type' = ? "
                        + "order by e.sequence",
                rs -> {
                    var ref = rs.getString("ref");
                    if (ref != null && ref.startsWith(AreaFitOnOpen.AREA)) {
                        var fits = rs.getString("fits");
                        out.putIfAbsent(ref.substring(AreaFitOnOpen.AREA.length()), fits == null || fits.isBlank()
                                ? List.of() : Arrays.stream(fits.split(",")).filter(c -> !c.isBlank()).toList());
                    }
                }, sessionPublicId, AreaFitOnOpen.TYPE);
        return out;
    }

    /**
     * The area to ask about a conversation in: the one it declared, unless EdrakQi told it that area does not cover
     * it — then the first governed area that does, or none (owner, 7 November 2026, SES-00001265: told merchant did
     * not cover a platform for Iraqi domain names, EdrakQi still asked Helix for experiences like it in merchant, and
     * offered the five it got back on small-business self-diagnosis and export readiness).
     */
    public static String areaToAskIn(JdbcTemplate jdbc, String sessionPublicId, String declared) {
        if (declared == null) {
            return null;
        }
        var told = told(jdbc, sessionPublicId);
        if (!told.containsKey(declared)) {
            return declared;
        }
        return told.get(declared).stream().filter(c -> !told.containsKey(c)).findFirst().orElse(null);
    }
}
