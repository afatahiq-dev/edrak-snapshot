package com.isc.edrak.authorityshadow;

import com.isc.edrak.governance.AuditService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * A capability's verdict set beside the fallback function's, toward qualification (ADR-095 §6.2). Record only: a
 * capability stays an advisor whatever this says, because Phase 4 is not authorized.
 *
 * <p>Both verdicts live in {@code aspect_confirmation} (ADR-068, V087): {@code confirmed_by_kind} CAPABILITY when a
 * bound capability decided a facet of an experience, FALLBACK when the map's fallback function's person did. They are
 * paired on the same facet of the same experience version: the experience's newest version when each was given. The
 * two paths exclude each other today, since the fallback does not act while a capability of the class is bound, and
 * production has no capability bound; so a pairing exists only when the record holds both (a capability decided, its
 * binding was revoked, and the fallback decided the same facet of the same version, or the other way round). Each
 * capability verdict is kept even unpaired, because its refusal is what ruling 5 would have acted on.
 *
 * <p>A verdict counts only when it is traceable: the requirement it judged (the facet, and for a refusal the unmet
 * requirement it names), the evidence (the knowledge version), the map version, and the capability's model or rule
 * version ({@code capability_reference.registry_version}). Otherwise it is void, and the reason is recorded.
 *
 * <p>Ruling 5 (a capability's refusal blocks; one appeal to a second reviewer of the same perspective) is proposed and
 * not approved: each refusal records what it would have done, labelled {@code PROPOSED_RULING}, and nothing acts on it.
 */
@Component
public class ShadowCapabilityVerdicts {

    public static final String RULING_5_REF = "ADR-095 ruling 5";
    public static final String PROPOSED_RULING = "PROPOSED_RULING";
    public static final String ADVISOR = "ADVISOR";
    public static final String WOULD_QUALIFY = "WOULD_QUALIFY";

    /** The mandatory facets of ADR-095 §6.4, for when map v2 does not say: compliance and data consent. */
    static final Set<String> MANDATORY_FACETS = Set.of("compliance", "data-consent");

    /** The proposed thresholds (ADR-095 §6.2). */
    public record Threshold(int minDecisions, double minAgreement) {
    }

    /** Where one capability stands on one facet over a window. */
    public record Qualification(String capabilityClass, String registryId, String facet, boolean mandatory,
                                long decisions, long agreed, Double agreement, long voided,
                                long mandatoryDisagreements, String status, Threshold threshold) {
    }

    private record Verdict(UUID id, UUID knowledgeVersionId, String knowledgePublicId, long knowledgeVersion,
                           String facet, String experienceRef, String decision, String capabilityClass,
                           String registryId, String mapRef, String note, Instant decidedAt, String registryVersion,
                           Long experienceVersion) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectProvider<ShadowAuthority> shadows;
    private final ShadowItems items;
    private final Clock clock;
    private final Threshold threshold;

    public ShadowCapabilityVerdicts(JdbcTemplate jdbc, ObjectProvider<ShadowAuthority> shadows, ShadowItems items,
                                    Clock clock,
                                    @Value("${edrak.authority-shadow.qualify-min-decisions:50}") int minDecisions,
                                    @Value("${edrak.authority-shadow.qualify-min-agreement:0.95}") double minAgreement) {
        this.jdbc = jdbc;
        this.shadows = shadows;
        this.items = items;
        this.clock = clock;
        this.threshold = new Threshold(minDecisions, minAgreement);
    }

    public Threshold threshold() {
        return threshold;
    }

    /** Pairs every capability verdict on the facets of the experiences a knowledge version was decided as. */
    public int pairForKnowledgeVersion(UUID knowledgeVersionId) {
        var total = 0;
        for (var key : jdbc.query("select distinct experience_ref, facet_code from aspect_confirmation "
                + "where knowledge_version_id = ?", (rs, n) -> new String[]{rs.getString(1), rs.getString(2)},
                knowledgeVersionId)) {
            total += pairFor(key[0], key[1]);
        }
        return total;
    }

    /** Pairs every capability verdict on a facet that anyone decided since {@code since}: the backfill's half. */
    public int pairSince(Instant since) {
        var total = 0;
        for (var key : jdbc.query("select distinct experience_ref, facet_code from aspect_confirmation "
                + "where decided_at >= ?", (rs, n) -> new String[]{rs.getString(1), rs.getString(2)},
                Timestamp.from(since))) {
            total += pairFor(key[0], key[1]);
        }
        return total;
    }

    /**
     * Records each capability verdict on one facet of one experience, beside the fallback's latest verdict on the same
     * experience version when there is one. Idempotent: a verdict already recorded only gains its pair.
     *
     * @return the capability verdicts recorded or paired anew
     */
    int pairFor(String experienceRef, String facet) {
        var capabilities = verdicts(experienceRef, facet, "CAPABILITY");
        if (capabilities.isEmpty()) {
            return 0;
        }
        var fallbacks = verdicts(experienceRef, facet, "FALLBACK");
        var changed = 0;
        for (var c : capabilities) {
            if (c.capabilityClass() == null || c.registryId() == null) {
                continue;
            }
            var paired = fallbacks.stream().filter(f -> Objects.equals(f.experienceVersion(), c.experienceVersion()))
                    .findFirst().orElse(null);
            var voided = voidReason(c);
            var refused = "REJECTED".equals(c.decision());
            String effect = null;
            if (refused) {
                var label = c.experienceRef() + (c.experienceVersion() == null ? "" : " v" + c.experienceVersion());
                effect = voided == null
                        ? "Would block the " + c.facet() + " aspect of " + label + " until what it requires is met, "
                          + "or overturned on one appeal to a second reviewer of the " + c.facet() + " perspective."
                        : "Void (" + voided + "): a refusal that cannot be traced would not block under ruling 5.";
            }
            changed += jdbc.update("""
                            insert into authority_shadow_capability_verdict (id, capability_confirmation_id,
                                fallback_confirmation_id, capability_class, capability_registry_id, capability_version,
                                facet_code, mandatory, experience_public_id, experience_version, knowledge_public_id,
                                knowledge_version, map_ref, capability_verdict, fallback_verdict, agrees, traceable,
                                void_reason, capability_refused, proposed_effect, proposed_ruling_status,
                                proposed_ruling_ref, decided_at, recorded_at)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            on conflict (capability_confirmation_id) do update
                                set fallback_confirmation_id = excluded.fallback_confirmation_id,
                                    fallback_verdict = excluded.fallback_verdict,
                                    agrees = excluded.agrees,
                                    recorded_at = excluded.recorded_at
                                where authority_shadow_capability_verdict.fallback_confirmation_id
                                      is distinct from excluded.fallback_confirmation_id""",
                    UUID.randomUUID(), c.id(), paired == null ? null : paired.id(), c.capabilityClass(),
                    c.registryId(), c.registryVersion(), c.facet(), mandatory(c), c.experienceRef(),
                    c.experienceVersion(), c.knowledgePublicId(), c.knowledgeVersion(), c.mapRef(), c.decision(),
                    paired == null ? null : paired.decision(),
                    paired == null ? null : paired.decision().equals(c.decision()), voided == null, voided, refused,
                    effect, refused ? PROPOSED_RULING : null, refused ? RULING_5_REF : null,
                    Timestamp.from(c.decidedAt()), Timestamp.from(clock.instant()));
        }
        return changed;
    }

    /**
     * Per capability and facet over {@code [from, to)}: traceable paired decisions, agreement with the fallback,
     * void verdicts and disagreements on a mandatory requirement. Only verdicts given under the capability's current
     * model or rule version count: ADR-095 §6.2 returns a capability to advisor when its model or rules change.
     */
    public List<Qualification> qualification(Instant from, Instant to) {
        return jdbc.query("""
                select v.capability_class, v.capability_registry_id, v.facet_code, bool_or(v.mandatory) as mandatory,
                       count(*) filter (where v.traceable and v.agrees is not null) as decisions,
                       count(*) filter (where v.traceable and v.agrees) as agreed,
                       count(*) filter (where not v.traceable) as voided,
                       count(*) filter (where v.traceable and v.mandatory and not v.agrees) as mandatory_disagreements
                from authority_shadow_capability_verdict v
                left join capability_reference cr on cr.registry_id = v.capability_registry_id
                where v.decided_at >= ? and v.decided_at < ?
                  and (cr.id is null or v.capability_version is not distinct from cr.registry_version)
                  -- §6.2: a change of the map returns every capability to advisor, so only verdicts given
                  -- under the confirmed map count (all of them while none is confirmed).
                  and (not exists (select 1 from aspect_authority_map_version where state = 'CONFIRMED')
                       or v.map_ref = (select m.public_id || '@' || mv.version
                                       from aspect_authority_map_version mv
                                       join aspect_authority_map m on m.id = mv.map_id
                                       where mv.state = 'CONFIRMED'))
                group by v.capability_class, v.capability_registry_id, v.facet_code
                order by v.capability_class, v.capability_registry_id, v.facet_code""",
                this::qualification, Timestamp.from(from), Timestamp.from(to));
    }

    /** Traceable capability refusals over {@code [from, to)}: what ruling 5 would have applied to. */
    public long refusalsRuling5WouldApplyTo(Instant from, Instant to) {
        var n = jdbc.queryForObject("""
                select count(*) from authority_shadow_capability_verdict
                where capability_refused and traceable and decided_at >= ? and decided_at < ?""",
                Long.class, Timestamp.from(from), Timestamp.from(to));
        return n == null ? 0 : n;
    }

    private Qualification qualification(ResultSet rs, int n) throws SQLException {
        var decisions = rs.getLong("decisions");
        var agreed = rs.getLong("agreed");
        var mandatoryDisagreements = rs.getLong("mandatory_disagreements");
        Double agreement = decisions == 0 ? null : (double) agreed / decisions;
        var qualifies = decisions >= threshold.minDecisions() && agreement != null
                && agreement >= threshold.minAgreement() && mandatoryDisagreements == 0;
        return new Qualification(rs.getString("capability_class"), rs.getString("capability_registry_id"),
                rs.getString("facet_code"), rs.getBoolean("mandatory"), decisions, agreed, agreement,
                rs.getLong("voided"), mandatoryDisagreements, qualifies ? WOULD_QUALIFY : ADVISOR, threshold);
    }

    private List<Verdict> verdicts(String experienceRef, String facet, String kind) {
        return jdbc.query("""
                select a.id, a.knowledge_version_id, a.knowledge_public_id, a.knowledge_version, a.facet_code,
                       a.experience_ref, a.decision, a.capability_class, a.registry_id, a.map_ref, a.note, a.decided_at,
                       (select cr.registry_version from capability_reference cr where cr.registry_id = a.registry_id)
                           as registry_version,
                       (select max(v.version) from experience_version v join experience e on e.id = v.experience_id
                        where e.public_id = a.experience_ref and v.created_at <= a.decided_at) as experience_version
                from aspect_confirmation a
                where a.experience_ref = ? and a.facet_code = ? and a.confirmed_by_kind = ?
                order by a.decided_at desc, a.id""", (rs, n) -> new Verdict(rs.getObject("id", UUID.class),
                        rs.getObject("knowledge_version_id", UUID.class), rs.getString("knowledge_public_id"),
                        rs.getLong("knowledge_version"), rs.getString("facet_code"), rs.getString("experience_ref"),
                        rs.getString("decision"), rs.getString("capability_class"), rs.getString("registry_id"),
                        rs.getString("map_ref"), rs.getString("note"), rs.getTimestamp("decided_at").toInstant(),
                        rs.getString("registry_version"), (Long) rs.getObject("experience_version")),
                experienceRef, facet, kind);
    }

    /** Null when the verdict is traceable; otherwise what is missing, in words. */
    static String voidReasonOf(String facet, String decision, String note, String knowledgePublicId, String mapRef,
                               String registryVersion) {
        var missing = new ArrayList<String>();
        if (facet == null || facet.isBlank() || ("REJECTED".equals(decision) && (note == null || note.isBlank()))) {
            missing.add("no requirement named");
        }
        if (knowledgePublicId == null || knowledgePublicId.isBlank()) {
            missing.add("no evidence");
        }
        if (mapRef == null || mapRef.isBlank()) {
            missing.add("no map version");
        }
        if (registryVersion == null || registryVersion.isBlank()) {
            missing.add("no model or rule version");
        }
        return missing.isEmpty() ? null : String.join("; ", missing);
    }

    private static String voidReason(Verdict c) {
        return voidReasonOf(c.facet(), c.decision(), c.note(), c.knowledgePublicId(), c.mapRef(), c.registryVersion());
    }

    /** Whether map v2 marks the facet, or the evidence's area, mandatory; ADR-095 §6.4's facets when it does not say. */
    private boolean mandatory(Verdict c) {
        var shadow = shadows.getIfAvailable();
        if (shadow != null) {
            var areas = items.areasOf(AuditService.OBJECT_KNOWLEDGE_VERSION, c.knowledgeVersionId());
            var expected = shadow.wouldDecide(new ShadowAuthority.Item(AuditService.OBJECT_KNOWLEDGE_VERSION,
                    c.knowledgeVersionId(), areas, c.facet()));
            if (expected.isPresent()) {
                return expected.get().mandatory();
            }
        }
        return MANDATORY_FACETS.contains(c.facet());
    }
}
