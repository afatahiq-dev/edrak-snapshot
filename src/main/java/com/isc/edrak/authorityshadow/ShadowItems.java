package com.isc.edrak.authorityshadow;

import com.isc.edrak.component.ComponentRegister;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.pain.PainRegister;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * What the shadow needs to know of a decided item to ask map v2 about it (ADR-095 §4): the areas it belongs to and,
 * when it is a facet's evidence, the facet. Read from the item's own record, one indexed query each, never guessed.
 *
 * <p>Areas are the domain codes the version itself carries; a pain and a component name one area; a principle's area
 * is the constitutional domain it is decided under ({@code constitution}, {@code operating}, {@code vision}). An item
 * of any other kind answers no areas, and map v2 decides whether it covers it.
 */
@Component
public class ShadowItems {

    static final String TRANSACTION_PATTERN_VERSION = "TRANSACTION_PATTERN_VERSION";

    private final JdbcTemplate jdbc;

    public ShadowItems(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The item's areas, as its own record holds them; empty when it has none or is not a kind that carries one. */
    public List<String> areasOf(String objectType, UUID objectId) {
        var sql = switch (objectType) {
            case AuditService.OBJECT_KNOWLEDGE_VERSION -> "select domain_codes from knowledge_version where id = ?";
            case AuditService.OBJECT_EXPERIENCE_VERSION -> "select domain_codes from experience_version where id = ?";
            case PainRegister.OBJECT_PAIN_VERSION -> "select array[area_code] from pain_version where id = ?";
            case AuditService.OBJECT_PERSONA_VERSION -> "select domain_codes from persona_version where id = ?";
            case AuditService.OBJECT_OUTCOME_VERSION ->
                    "select domain_codes from outcome_definition_version where id = ?";
            case AuditService.OBJECT_PATTERN_VERSION ->
                    "select domain_codes from experience_pattern_version where id = ?";
            case AuditService.OBJECT_DECISION_RECORD -> "select domain_codes from decision_record where id = ?";
            case TRANSACTION_PATTERN_VERSION -> "select domain_codes from transaction_pattern_version where id = ?";
            case ComponentRegister.OBJECT_COMPONENT_VERSION -> "select array[c.domain_code] from component_version v "
                    + "join component c on c.id = v.component_id where v.id = ?";
            case AuditService.OBJECT_PRINCIPLE_VERSION -> "select array[case p.scope when 'experience' then "
                    + "'constitution' else p.scope end] from constitution_version v "
                    + "join constitution_principle p on p.id = v.principle_id where v.id = ?";
            default -> null;
        };
        if (sql == null) {
            return List.of();
        }
        var rows = jdbc.query(sql, (rs, n) -> strings(rs.getArray(1)), objectId);
        return rows.isEmpty() ? List.of() : rows.getFirst();
    }

    /**
     * The facet a knowledge version is evidence for: the one it was decided as (ADR-068, {@code aspect_confirmation}),
     * else the one it is filed against when it carries exactly one {@code facet:} tag. Null for anything else.
     */
    public String facetOf(String objectType, UUID objectId) {
        if (!AuditService.OBJECT_KNOWLEDGE_VERSION.equals(objectType)) {
            return null;
        }
        var decidedAs = jdbc.queryForList("""
                select facet_code from aspect_confirmation where knowledge_version_id = ?
                order by decided_at desc limit 1""", String.class, objectId);
        if (!decidedAs.isEmpty()) {
            return decidedAs.getFirst();
        }
        var tags = jdbc.query("""
                select array(select substr(c, 7) from unnest(concept_codes) c where c like 'facet:%' order by 1)
                from knowledge_version where id = ?""", (rs, n) -> strings(rs.getArray(1)), objectId);
        return tags.size() == 1 && tags.getFirst().size() == 1 ? tags.getFirst().getFirst() : null;
    }

    static List<String> strings(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        var out = new ArrayList<String>();
        for (var value : (Object[]) array.getArray()) {
            if (value != null && !value.toString().isBlank()) {
                out.add(value.toString());
            }
        }
        return List.copyOf(out);
    }
}
