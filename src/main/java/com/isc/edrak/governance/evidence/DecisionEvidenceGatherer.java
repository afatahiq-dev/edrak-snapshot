package com.isc.edrak.governance.evidence;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.DecisionTaken;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.pain.PainContests;
import com.isc.edrak.pain.PainHelixWeights;
import com.isc.edrak.pain.PainRegister;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What lay in front of a decision (ADR-095 §2, Phase 1), read from what EdrakQi already holds, at the moment it is
 * recorded: a handful of indexed queries, never a model and never an outside call.
 *
 * <ul>
 *   <li>For it: what the version cites ({@code object_source_ref}), the people observed saying a pain, and Helix's
 *       latest weighing of a pain when it says the pain is real and core.</li>
 *   <li>Against it: Helix's weighing of a pain saying it is not real or not core; a standing contest of the pain
 *       (OPEN or RESPONDED), by Helix or a person (ADR-090 amendment 2); an open or proposed CONTRADICTS on the
 *       knowledge; the critic's violations on the experience version. On a reject the two sides swap where the
 *       evidence speaks to the item's truth (Helix, contradictions, the critic); what an item cites and who said it are
 *       counted for a confirmation only.</li>
 *   <li>Confidence: Helix's importance of a pain and the ENR- it came from. Nothing else here is a confidence, so
 *       everything else has none.</li>
 *   <li>A contest's decision (ADR-090 amendment 3, object type {@code PAIN_CONTEST}): the three positions — the
 *       raiser's (Helix's weighing with its fields, or the person's), the expert's response, and the rationale as the
 *       decision's own reasoning.</li>
 * </ul>
 *
 * <p>References, never copies: a reader follows the ref to the thing itself, through that thing's own gates.
 */
@Component
public class DecisionEvidenceGatherer {

    /** At most this many references of one kind travel with a decision: enough to follow, never the whole record. */
    static final int MOST = 20;

    private static final tools.jackson.databind.ObjectMapper JSON = new tools.jackson.databind.ObjectMapper();

    /** What the record holds of one decision, besides the decision itself. */
    public record Gathered(String objectPublicId, Long objectVersion, String actorType,
                           List<Map<String, Object>> supporting, List<Map<String, Object>> contradicting,
                           String confidence, String confidenceSource) {
    }

    private record Resolved(String publicId, Long version, UUID parentId) {
    }

    private final JdbcTemplate jdbc;
    private final PainHelixWeights helix;

    public DecisionEvidenceGatherer(JdbcTemplate jdbc, PainHelixWeights helix) {
        this.jdbc = jdbc;
        this.helix = helix;
    }

    public Gathered gather(DecisionTaken d) {
        var confirming = d.decision() == ValidationDecision.APPROVE;
        var supporting = new ArrayList<Map<String, Object>>();
        var contradicting = new ArrayList<Map<String, Object>>();
        // What speaks against the item supports rejecting it, and the other way round.
        var against = confirming ? contradicting : supporting;
        var forIt = confirming ? supporting : contradicting;
        String confidence = null;
        String confidenceSource = null;

        var resolved = resolve(d);
        if (confirming) {
            citations(d, supporting);
        }
        switch (d.objectType()) {
            case PainRegister.OBJECT_PAIN_VERSION -> {
                if (resolved.publicId() != null) {
                    var weighing = helix.of(List.of(resolved.publicId())).get(resolved.publicId());
                    if (weighing != null) {
                        confidence = weighing.importance();
                        confidenceSource = weighing.enrichmentRef();
                        var item = item("HELIX_WEIGHING", weighing.enrichmentRef());
                        item.put("real", weighing.real());
                        item.put("core", weighing.core());
                        item.put("importance", weighing.importance());
                        if (weighing.weighedRef() != null && !weighing.weighedRef().equals(resolved.publicId())) {
                            item.put("weighed", weighing.weighedRef());
                        }
                        item.put("standing", PainHelixWeights.STANDING);
                        if (Boolean.FALSE.equals(weighing.real()) || Boolean.FALSE.equals(weighing.core())) {
                            against.add(item);
                        } else if (Boolean.TRUE.equals(weighing.real()) && Boolean.TRUE.equals(weighing.core())) {
                            forIt.add(item);
                        } else if (confirming && Boolean.TRUE.equals(weighing.real())) {
                            supporting.add(item);
                        }
                        challenges(weighing, against);
                    }
                }
                if (resolved.parentId() != null) {
                    contests(resolved.parentId(), against);
                }
                if (confirming && resolved.parentId() != null) {
                    observations(resolved.parentId(), supporting);
                }
            }
            case AuditService.OBJECT_KNOWLEDGE_VERSION -> contradictions(d.objectId(), resolved.parentId(), against);
            case PainContests.OBJECT_PAIN_CONTEST -> positions(d.objectId(), against, forIt);
            case AuditService.OBJECT_EXPERIENCE_VERSION -> {
                if (resolved.parentId() != null && resolved.version() != null) {
                    critique(resolved.parentId(), resolved.version(), against);
                }
            }
            default -> {
            }
        }
        return new Gathered(resolved.publicId(), resolved.version(), actorType(d), List.copyOf(supporting),
                List.copyOf(contradicting), confidence, confidenceSource);
    }

    /** How a decision's object and decider are named on the record, without the evidence. */
    public record Named(String objectPublicId, Long objectVersion, String actorType) {
    }

    /**
     * The object's public id and version and the decider's actor type, read exactly as {@link #gather} reads them:
     * for a reader that needs to name the decision (the Phase 2 shadow comparison) without gathering its evidence.
     */
    public Named name(DecisionTaken d) {
        var resolved = resolve(d);
        return new Named(resolved.publicId(), resolved.version(), actorType(d));
    }

    /** The object's public id and version, and its parent's id where evidence hangs off the parent. */
    private Resolved resolve(DecisionTaken d) {
        var sql = switch (d.objectType()) {
            case PainRegister.OBJECT_PAIN_VERSION -> "select p.public_id, v.version, p.id from pain_version v "
                    + "join pain p on p.id = v.pain_id where v.id = ?";
            case AuditService.OBJECT_KNOWLEDGE_VERSION -> "select e.public_id, v.version, e.id from knowledge_version v "
                    + "join knowledge_entry e on e.id = v.knowledge_id where v.id = ?";
            case AuditService.OBJECT_EXPERIENCE_VERSION -> "select e.public_id, v.version, e.id "
                    + "from experience_version v join experience e on e.id = v.experience_id where v.id = ?";
            case PainContests.OBJECT_PAIN_CONTEST -> "select public_id, pain_version, pain_id from pain_contest "
                    + "where id = ?";
            default -> null;
        };
        if (sql != null) {
            var rows = jdbc.query(sql, (rs, n) -> new Resolved(rs.getString(1), rs.getLong(2),
                    rs.getObject(3, UUID.class)), d.objectId());
            if (!rows.isEmpty()) {
                return rows.getFirst();
            }
        }
        // Everything else is named by the audit row its decision wrote beside the validation record.
        var rows = jdbc.query("""
                select object_public_id, object_version from audit_event
                where object_type = ? and object_id = ? and object_public_id is not null
                order by occurred_at desc limit 1""",
                (rs, n) -> new Resolved(rs.getString(1), (Long) rs.getObject(2), null), d.objectType(), d.objectId());
        return rows.isEmpty() ? new Resolved(null, null, null) : rows.getFirst();
    }

    /** Whether the decider acted as a person, an agent or the system: from the decision's own audit row. */
    private String actorType(DecisionTaken d) {
        if (d.correlationId() == null) {
            var rows = jdbc.queryForList("""
                    select actor_type from audit_event
                    where object_type = ? and object_id = ? and actor = ? and outcome = 'ALLOWED'
                    order by occurred_at desc limit 1""", String.class, d.objectType(), d.objectId(), d.decidedBy());
            return rows.isEmpty() ? null : rows.getFirst();
        }
        var rows = jdbc.queryForList("""
                select actor_type from audit_event
                where correlation_id = ? and actor = ? and outcome = 'ALLOWED'
                order by (object_id = ?) desc, occurred_at desc limit 1""", String.class,
                d.correlationId(), d.decidedBy(), d.objectId());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private void citations(DecisionTaken d, List<Map<String, Object>> into) {
        jdbc.query("""
                select id, source_fragment_id, resolved_at is not null or source_fragment_id is not null
                from object_source_ref where object_type = ? and object_id = ?
                order by created_at, id limit ?""", rs -> {
            var item = item("CITATION", rs.getString(1));
            item.put("fragment", rs.getString(2));
            item.put("resolved", rs.getBoolean(3));
            into.add(item);
        }, d.objectType(), d.objectId(), MOST);
    }

    /** The people observed saying the pain: how many, and the latest observations to follow. */
    private void observations(UUID painId, List<Map<String, Object>> into) {
        var people = jdbc.queryForObject("select count(distinct person_key) from pain_observation where pain_id = ?",
                Long.class, painId);
        if (people == null || people == 0) {
            return;
        }
        var refs = jdbc.queryForList("""
                select id::text from pain_observation where pain_id = ?
                order by observed_at desc, id limit ?""", String.class, painId, MOST);
        var item = item("OBSERVATIONS", null);
        item.put("people", people);
        item.put("observations", refs);
        into.add(item);
    }

    /**
     * The three positions a contest's decision is taken over (ADR-090 amendment 3; the decision's own rationale is its
     * reasoning): what the contest said — Helix's weighing with its fields ({@code HELIX_POSITION}, the ENR-), or the
     * person's ({@code RAISED_POSITION}, the PCT-) — which speaks against the pain; and the expert's response
     * ({@code EXPERT_RESPONSE}): DISAGREE speaks for the pain, AGREE against it. A decision taken without the expert's
     * answer says so ({@code EXPERT_DID_NOT_ANSWER}, against the pain: nobody stood by it). UPHELD is recorded as a
     * confirmation of the pain standing, OVERTURNED as a reject, so the sides fall as they do for any decision.
     */
    private void positions(UUID contestId, List<Map<String, Object>> against, List<Map<String, Object>> forIt) {
        jdbc.query("""
                select c.public_id, c.source, c.raised_by, c.enrichment_ref, c.evidence::text, c.responded_by,
                       c.position, c.response_evidence::text, c.decided_without_response, s.weight::text
                from pain_contest c
                left join enrichment_request r on r.public_id = c.enrichment_ref
                left join enrichment_suggestion s on s.request_id = r.id and s.object_kind = 'PAIN_WEIGHT'
                where c.id = ? order by s.position nulls last limit 1""", rs -> {
            if ("HELIX".equals(rs.getString(2)) && rs.getString(4) != null) {
                var item = item("HELIX_POSITION", rs.getString(4));
                item.put("contest", rs.getString(1));
                var weight = jsonObject(rs.getString(10));
                for (var key : List.of("real", "core", "importance", "severity", "frequency")) {
                    if (weight.get(key) != null) {
                        item.put(key, weight.get(key));
                    }
                }
                // ADR-053 amendment 7: the alternatives and challenges (SUG-) Helix's position cites.
                var cites = jsonList(rs.getString(5)).stream().filter(r -> r.startsWith("SUG-")).toList();
                if (!cites.isEmpty()) {
                    item.put("cites", cites);
                }
                item.put("standing", PainHelixWeights.STANDING);
                against.add(item);
            } else {
                var item = item("RAISED_POSITION", rs.getString(1));
                item.put("raisedBy", rs.getString(3));
                item.put("evidence", jsonList(rs.getString(5)));
                against.add(item);
            }
            if (rs.getString(6) != null) {
                var item = item("EXPERT_RESPONSE", rs.getString(1));
                item.put("respondedBy", rs.getString(6));
                item.put("position", rs.getString(7));
                item.put("evidence", jsonList(rs.getString(8)));
                ("DISAGREE".equals(rs.getString(7)) ? forIt : against).add(item);
            } else if (rs.getBoolean(9)) {
                against.add(item("EXPERT_DID_NOT_ANSWER", rs.getString(1)));
            }
        }, contestId);
    }

    /**
     * The challenges to the pain Helix offered in its latest weighing (ADR-053 amendment 7), each a {@code SUG-}, that
     * no person declined: open challenges, which speak to the pain's truth — against a confirmation, for a reject.
     */
    private void challenges(PainHelixWeights.Helix weighing, List<Map<String, Object>> against) {
        var refs = weighing.challenges().stream().map(PainHelixWeights.HelixChallenge::ref)
                .filter(r -> r != null && !r.isBlank()).distinct().limit(MOST).toList();
        if (refs.isEmpty()) {
            return;
        }
        var declined = new java.util.HashSet<>(jdbc.queryForList("""
                select s.public_id from helix_suggestion s
                where s.public_id = any(?) and exists (select 1 from helix_suggestion_outcome o
                                                       where o.suggestion_id = s.id and o.outcome = 'DECLINED')""",
                String.class, (Object) refs.toArray(String[]::new)));
        for (var c : weighing.challenges()) {
            if (c.ref() == null || declined.contains(c.ref()) || !refs.contains(c.ref())) {
                continue;
            }
            var item = item("HELIX_CHALLENGE", c.ref());
            item.put("enrichmentRef", weighing.enrichmentRef());
            item.put("challenge", c.challenge());
            if (!c.sources().isEmpty()) {
                item.put("sources", c.sources().size());
            }
            item.put("standing", PainHelixWeights.STANDING);
            against.add(item);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> jsonObject(String text) {
        if (text == null) {
            return Map.of();
        }
        try {
            return JSON.readValue(text, Map.class);
        } catch (RuntimeException unreadable) {
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> jsonList(String text) {
        if (text == null) {
            return List.of();
        }
        try {
            return ((List<Object>) JSON.readValue(text, List.class)).stream().map(String::valueOf).toList();
        } catch (RuntimeException unreadable) {
            return List.of();
        }
    }

    /**
     * The pain's standing contests, OPEN or RESPONDED (ADR-090 amendments 2 and 3): Helix's weighing or a person
     * saying it is not real or not core, not yet decided. The contest's reference, who raised it and the version it contests; its reason stays on it.
     */
    private void contests(UUID painId, List<Map<String, Object>> into) {
        jdbc.query("""
                select public_id, source, raised_by, pain_version, enrichment_ref from pain_contest
                where pain_id = ? and state in ('OPEN', 'RESPONDED') order by opened_at, public_id limit ?""",
                rs -> {
            var item = item("CONTEST", rs.getString(1));
            item.put("source", rs.getString(2));
            item.put("raisedBy", rs.getString(3));
            item.put("painVersion", rs.getLong(4));
            if (rs.getString(5) != null) {
                item.put("enrichmentRef", rs.getString(5));
            }
            into.add(item);
        }, painId, MOST);
    }

    /** An open or proposed CONTRADICTS touching the knowledge entry or this version (ADR-038). */
    private void contradictions(UUID versionId, UUID entryId, List<Map<String, Object>> into) {
        var entry = entryId == null ? versionId : entryId;
        jdbc.query("""
                select public_id, state from knowledge_relationship
                where relationship_type = 'CONTRADICTS' and state in ('PROPOSED', 'CONFIRMED')
                  and (source_object_id in (?, ?) or target_object_id in (?, ?))
                order by public_id limit ?""", rs -> {
            var item = item("CONTRADICTION", rs.getString(1));
            item.put("state", rs.getString(2));
            into.add(item);
        }, entry, versionId, entry, versionId, MOST);
    }

    /** The critic's latest critique of this experience version, when it found a violation. */
    private void critique(UUID experienceId, long version, List<Map<String, Object>> into) {
        jdbc.query("""
                select c.public_id, c.violation_count,
                       array(select distinct f.principle_code from critique_finding f
                             where f.critique_id = c.id and f.severity = 'VIOLATION' order by 1) as principles
                from critique c where c.experience_id = ? and c.experience_version = ?
                order by c.created_at desc limit 1""", rs -> {
            if (rs.getInt(2) > 0) {
                var item = item("CRITIC_CONCERN", rs.getString(1));
                item.put("violations", rs.getInt(2));
                item.put("principles", List.of((String[]) rs.getArray(3).getArray()));
                into.add(item);
            }
        }, experienceId, version);
    }

    private static Map<String, Object> item(String kind, String ref) {
        var item = new LinkedHashMap<String, Object>();
        item.put("kind", kind);
        if (ref != null) {
            item.put("ref", ref);
        }
        return item;
    }
}
