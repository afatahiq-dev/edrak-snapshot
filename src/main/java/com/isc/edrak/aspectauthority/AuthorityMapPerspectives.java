package com.isc.edrak.aspectauthority;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * What a map version adds to ADR-068's facets under ADR-095 (V144): its knowledge perspectives and its mandatory
 * areas.
 *
 * <p>Version 1 has neither; version 2 has both. Read by the map's API, to show them, and by the Phase 2 shadow
 * ({@code com.isc.edrak.authorityshadow}), to say who the map would name. No ADR-068 reader reads this, and nothing
 * that allows or refuses a decision may.
 */
@Service
public class AuthorityMapPerspectives {

    /**
     * Who holds knowledge authority over one kind of object.
     *
     * @param objectKind       {@code KNOWLEDGE}, {@code PAIN}, {@code EXPERIENCE} (a broken experience),
     *                         {@code COMPONENT}, {@code PERSONA}, {@code EVIDENCE_FACT} (the facts of
     *                         {@code principle:}/{@code vision:} evidence) or {@code CUSTOMER_VALUE}
     * @param holder           {@code AREA_EXPERT}: the people named expert for the item's areas
     * @param fallbackFunction who decides while the area has none: {@code AREA}, or a function code
     * @param rulingStatus     {@code APPROVED} or {@code PROPOSED_RULING}
     * @param rulingRef        the ruling a {@code PROPOSED_RULING} rests on, e.g. {@code ADR-095 ruling 7}; else null
     */
    public record KnowledgeEntry(String objectKind, String holder, String fallbackFunction, String rulingStatus,
                                 String rulingRef) {
    }

    /** An area whose every decision is a mandatory requirement (ADR-095 §6.4), and why. */
    public record MandatoryArea(String domainCode, String reason) {
    }

    private final JdbcTemplate jdbc;

    public AuthorityMapPerspectives(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The version's knowledge perspectives, by kind; empty for a version that has none (version 1). */
    @Transactional(readOnly = true)
    public List<KnowledgeEntry> knowledgeEntries(UUID versionId) {
        if (versionId == null) {
            return List.of();
        }
        return jdbc.query("SELECT object_kind, holder, fallback_function, ruling_status, ruling_ref "
                        + "FROM authority_map_knowledge_entry WHERE version_id = ? ORDER BY object_kind",
                (rs, i) -> new KnowledgeEntry(rs.getString("object_kind"), rs.getString("holder"),
                        rs.getString("fallback_function"), rs.getString("ruling_status"), rs.getString("ruling_ref")),
                versionId);
    }

    /** The version's mandatory areas, by code; empty for a version that has none. */
    @Transactional(readOnly = true)
    public List<MandatoryArea> mandatoryAreas(UUID versionId) {
        if (versionId == null) {
            return List.of();
        }
        return jdbc.query("SELECT domain_code, reason FROM authority_map_mandatory_area WHERE version_id = ? "
                        + "ORDER BY domain_code",
                (rs, i) -> new MandatoryArea(rs.getString("domain_code"), rs.getString("reason")), versionId);
    }
}
