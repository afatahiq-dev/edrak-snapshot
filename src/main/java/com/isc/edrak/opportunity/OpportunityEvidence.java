package com.isc.edrak.opportunity;

import com.isc.edrak.directed.DirectiveSchema;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.review.ExperienceJourneyService;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * What the record holds about a demanded experience, read for the candidate
 * rule and the wire (BAIP-001 §12A.1, §12A.2; ADR-057): its latest version,
 * its confirmed pains in the people's own words, its challenges tagged to an
 * ECD-001 facet, its completeness, and what Helix suggested about it. Read
 * only, from the governed record; nothing here is inferred.
 */
@Component
public class OpportunityEvidence {

    private static final Logger log = LoggerFactory.getLogger(OpportunityEvidence.class);

    private final JdbcTemplate jdbc;
    private final ObjectProvider<ExperienceJourneyService> journeys;
    /** Which pain is the core pain (ADR-088); none in a test that builds the evidence by hand: then by id. */
    private ObjectProvider<com.isc.edrak.pain.CorePain> corePain;

    public OpportunityEvidence(JdbcTemplate jdbc, ObjectProvider<ExperienceJourneyService> journeys) {
        this.jdbc = jdbc;
        this.journeys = journeys;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCorePain(ObjectProvider<com.isc.edrak.pain.CorePain> corePain) {
        this.corePain = corePain;
    }

    /** The experience's latest version as it stands. */
    public record Version(UUID experienceId, String publicId, long version, String state, String name, String intent,
                          List<String> domainCodes, List<String> knowledgeRefs) {

        public String domain() {
            return domainCodes.isEmpty() ? "" : domainCodes.getFirst();
        }
    }

    public Optional<Version> latest(String experiencePublicId) {
        return jdbc.query("""
                select e.id, e.public_id, v.version, v.state, v.name, v.intent, v.domain_codes, v.knowledge_refs
                from experience e join experience_version v on v.experience_id = e.id
                where e.public_id = ? and v.state in ('PROPOSED', 'CONFIRMED')
                order by case v.state when 'CONFIRMED' then 0 else 1 end, v.version desc limit 1
                """, (rs, i) -> new Version((UUID) rs.getObject(1), rs.getString(2), rs.getLong(3), rs.getString(4),
                rs.getString(5), rs.getString(6), strings(rs.getArray(7)), strings(rs.getArray(8))),
                experiencePublicId).stream().findFirst();
    }

    /**
     * Confirmed pains related to the experience: ref, the people's own words, who suffers it — the core pain first
     * (ADR-088: Helix core, Helix importance, distinct people, then id), no longer the lowest id first.
     */
    public List<Map<String, Object>> confirmedPains(UUID experienceId) {
        var out = new ArrayList<Map<String, Object>>();
        for (var row : jdbc.queryForList("""
                select distinct p.public_id as ref, pv.statement, pv.statement_language as language, pv.felt_by,
                       pv.area_code as area, pr.relation_type as relation
                from pain_relationship pr join pain p on p.id = pr.pain_id
                join pain_version pv on pv.pain_id = p.id and pv.state = 'CONFIRMED'
                where pr.experience_id = ? and pr.state in ('PROPOSED', 'CONFIRMED')
                  and p.merged_into is null and p.archived_at is null
                order by p.public_id
                """, experienceId)) {
            out.add(new LinkedHashMap<>(row));
        }
        return byWeight(out);
    }

    /**
     * Pains as the evidence lists them (each a map with its {@code ref}), the core pain first, by {@link
     * com.isc.edrak.pain.CorePain#ORDER}; as given when the weighing cannot be read.
     */
    public List<Map<String, Object>> byWeight(List<Map<String, Object>> pains) {
        var weigher = corePain == null ? null : corePain.getIfAvailable();
        if (weigher == null || pains.size() < 2) {
            return pains;
        }
        var order = weigher.ordered(pains.stream().map(p -> String.valueOf(p.get("ref"))).toList());
        var out = new ArrayList<>(pains);
        out.sort(java.util.Comparator.comparingInt(p -> {
            var at = order.indexOf(String.valueOf(p.get("ref")));
            return at < 0 ? Integer.MAX_VALUE : at;
        }));
        return out;
    }

    /** The core pain of the pains the evidence lists, and why (ADR-088); null when there is none or no weigher. */
    public com.isc.edrak.pain.CorePain.Choice corePainOf(List<Map<String, Object>> pains) {
        var weigher = corePain == null ? null : corePain.getIfAvailable();
        if (weigher == null || pains.isEmpty()) {
            return null;
        }
        return weigher.choose(pains.stream().map(p -> String.valueOf(p.get("ref"))).toList());
    }

    /**
     * Challenges (§12A.1): knowledge tagged {@code facet:<code>} with a challenge facet of ECD-001, bound to the
     * experience by {@code experience:EXP-…} or cited by its latest version; proposed or confirmed.
     */
    public List<Map<String, Object>> challenges(Version v) {
        var out = new ArrayList<Map<String, Object>>();
        var bound = ExperienceFacets.EXPERIENCE_TAG_PREFIX + v.publicId();
        for (var row : jdbc.queryForList("""
                select distinct on (k.public_id) k.public_id as ref, kv.title, kv.state, kv.concept_codes
                from knowledge_version kv join knowledge_entry k on k.id = kv.knowledge_id
                where kv.state in ('CONFIRMED', 'PROPOSED')
                  and (kv.concept_codes @> array[?]::text[] or k.public_id = any(?))
                order by k.public_id, case kv.state when 'CONFIRMED' then 0 else 1 end, kv.version desc
                """, bound, v.knowledgeRefs().toArray(String[]::new))) {
            var codes = row.get("concept_codes") instanceof Array a ? strings(a) : List.<String>of();
            for (var code : codes) {
                if (!code.startsWith(ExperienceFacets.TAG_PREFIX)) {
                    continue;
                }
                var facet = code.substring(ExperienceFacets.TAG_PREFIX.length());
                if (!DirectiveSchema.CHALLENGE_FACETS.contains(facet)) {
                    continue;
                }
                var c = new LinkedHashMap<String, Object>();
                c.put("facet", facet);
                c.put("statement", row.get("title"));
                c.put("ref", row.get("ref"));
                c.put("standing", row.get("state"));
                c.put("evidence", sessionsCited(String.valueOf(row.get("ref"))));
                if (facet.equals("capabilities")) {
                    c.put("gap", true);
                }
                out.add(c);
            }
        }
        return out;
    }

    /**
     * Whether a knowledge entry is a challenge (§12A.1): a proposed or confirmed version tagged {@code facet:<code>}
     * with a challenge facet of ECD-001. What wakes the candidate rule on a knowledge event (ADR-076).
     */
    public boolean isChallenge(String knowledgePublicId) {
        for (var codes : jdbc.query("""
                select kv.concept_codes from knowledge_version kv join knowledge_entry k on k.id = kv.knowledge_id
                where k.public_id = ? and kv.state in ('CONFIRMED', 'PROPOSED')
                """, (rs, i) -> strings(rs.getArray(1)), knowledgePublicId)) {
            for (var code : codes) {
                if (code.startsWith(ExperienceFacets.TAG_PREFIX) && DirectiveSchema.CHALLENGE_FACETS.contains(
                        code.substring(ExperienceFacets.TAG_PREFIX.length()))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The sealed sessions whose statements a proposal's quotes were bound to: {@code SES-…} refs. */
    private List<String> sessionsCited(String publicId) {
        return jdbc.queryForList("""
                select distinct s.public_id from object_source_ref r join source_fragment f on f.id = r.source_fragment_id
                join agent_session s on s.sealed_artifact_id = f.source_artifact_id
                where r.object_public_id = ?
                """, String.class, publicId);
    }

    /** What Helix answered about the experience: outside suggestions, never demand (§12A.3). */
    public List<String> outsideSuggestions(UUID experienceId) {
        return jdbc.queryForList("select public_id from enrichment_request where experience_id = ? and status = 'ANSWERED' "
                + "order by requested_at", String.class, experienceId);
    }

    /** ECD-001 coverage as the record stands (§12A.2 {@code completeness}); empty when it cannot be read. */
    public Map<String, Object> completeness(String experiencePublicId) {
        var service = journeys.getIfAvailable();
        if (service == null) {
            return Map.of();
        }
        try {
            var journey = service.journeyAsRecorded(experiencePublicId, CallerIdentity.system("edrakqi-opportunity"));
            if (journey == null || journey.readiness() == null) {
                return Map.of();
            }
            var r = journey.readiness();
            var out = new LinkedHashMap<String, Object>();
            out.put("facetsCovered", r.covered());
            out.put("of", r.of());
            out.put("missing", r.facets().stream().filter(f -> "MISSING".equals(f.status()))
                    .map(ExperienceJourneyService.FacetCoverage::code).toList());
            out.put("readiness", r.state());
            return out;
        } catch (RuntimeException unreadable) {
            log.debug("Completeness of {} could not be read: {}", experiencePublicId, unreadable.getMessage());
            return Map.of();
        }
    }

    private static List<String> strings(Array array) {
        try {
            return array == null ? List.of() : List.of((String[]) array.getArray());
        } catch (SQLException unreadable) {
            throw new IllegalStateException("an array column could not be read", unreadable);
        }
    }
}
