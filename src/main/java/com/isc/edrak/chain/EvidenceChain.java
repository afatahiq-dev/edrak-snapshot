package com.isc.edrak.chain;

import com.isc.edrak.capabilitycontext.CapabilityStandings;
import com.isc.edrak.common.Classification;
import com.isc.edrak.experience.Experience;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * The cognitive evidence chain of one experience (ADR-103 amendment 2, P5; the owner's memo of 10 November 2026: "show
 * the reasoning, not just the solution"). For every pain the record ties to the experience, the seven links, each from
 * a record and none inferred here:
 * <ol>
 *   <li><b>expressed pain</b>: the person's words, its state, and how it is tied to the experience;</li>
 *   <li><b>core-pain assessment</b>: Helix's latest weighing — real, core, why each, observed or inferred;</li>
 *   <li><b>related pains</b>: {@code pain_relation} (V173) — pains like it met elsewhere, what it may be a symptom of,
 *       and the pain on the record that says the same;</li>
 *   <li><b>comparable broken experiences</b>: REPAIR suggestions (V172) — what failed, and for whom;</li>
 *   <li><b>experiences that removed it</b>: how each was repaired or replaced and the pattern that removed it (REPAIR),
 *       how it would work here (ADAPTATION), and the experiences built to solve it (Helix's weighing);</li>
 *   <li><b>proposed experience</b>: the newest assembly and the steps that say they remove this pain (EAL
 *       {@code removes}, V173);</li>
 *   <li><b>required capabilities</b>: each step's capability with its standing in ISC's register — confirmed, promised
 *       or a gap (P4): a promise is never shown as delivered.</li>
 * </ol>
 * Where a link is empty for a pain the chain says so ({@code breaks}), so a reviewer sees where the reasoning stops.
 * Helix's words are Helix's, at 0.5. A person reads it, as the manufacturing chain; a pain above the reader's clearance
 * keeps its reference and its links' counts, its words withheld.
 */
@Service
public class EvidenceChain {

    public static final String ACTION_READ = "EVIDENCE_CHAIN_READ";

    /** The seven links, in the memo's order. */
    public static final List<String> LINKS = List.of("EXPRESSED_PAIN", "CORE_ASSESSMENT", "RELATED_PAINS",
            "COMPARABLE_BROKEN", "REMOVED_ELSEWHERE", "PROPOSED_EXPERIENCE", "REQUIRED_CAPABILITIES");

    private final JdbcTemplate jdbc;
    private final ExperienceLifecycleService experiences;
    private final ExperienceVersionRepository versions;
    private final ObjectProvider<CapabilityStandings> standings;
    private final AuditService audit;
    private final ObjectMapper json;

    public EvidenceChain(JdbcTemplate jdbc, ExperienceLifecycleService experiences,
                         ExperienceVersionRepository versions, ObjectProvider<CapabilityStandings> standings,
                         AuditService audit, ObjectMapper json) {
        this.jdbc = jdbc;
        this.experiences = experiences;
        this.versions = versions;
        this.standings = standings;
        this.audit = audit;
        this.json = json;
    }

    // ── what is read ──────────────────────────────────────────────────────

    /**
     * @param links  for each of {@link #LINKS}, whether every pain has it (the design's two: whether any step and any
     *               capability exist)
     * @param breaks one line per link missing, per pain or for the design
     */
    public record Chain(String experience, Long version, String name, String state, List<PainChain> pains,
                        Design design, Map<String, Boolean> links, List<String> breaks) {
    }

    /** One pain's links. {@code statement} null when withheld (above the reader's clearance). */
    public record PainChain(String ref, Long version, String state, String areaCode, String statement,
                            boolean withheld, List<String> tiedAs, Assessment assessment, List<Related> related,
                            List<Repair> broken, List<Removal> removedBy, List<String> removedInSteps,
                            Relief relief) {
    }

    /**
     * Whether this pain is removed here, three things never read as one (stage 2, part D): <b>intended</b> — the
     * design's steps that say they remove it; <b>implemented</b> — a build of this experience that was built or is live
     * (BR-); <b>measured</b> — a person's confirmed account of relief after it (BOC-, RELIEVED / PARTLY /
     * NOT_RELIEVED). An intention is never shown as an implementation, nor an implementation as relief.
     */
    public record Relief(List<String> intendedInSteps, List<String> implementedIn, List<Measured> measured) {
    }

    public record Measured(String outcomeRef, String buildRef, String relief) {
    }

    /**
     * Helix's case is Helix's claim. {@code basis} is what Helix said and EdrakQi accepted (OBSERVED only with a named
     * case or a source); {@code verification} is always {@value #UNVERIFIED}: EdrakQi does not check the source, so a
     * named source is never read as independently verified.
     */
    public static final String UNVERIFIED = "HELIX_CLAIM_SOURCE_NOT_VERIFIED";

    /** Helix's latest weighing of the pain. */
    public record Assessment(String enrichmentRef, Long painVersion, Boolean real, Boolean core, String importance,
                             Reason whyReal, Reason whyCore, String reasoning) {
    }

    public record Reason(String text, String basis) {
    }

    /** A related pain, as Helix related it ({@code pain_relation}). */
    public record Related(String kind, String text, String relatedPainRef, String suggestionRef, String sourceRef) {
    }

    /** A comparable experience that failed its people this way (a REPAIR's broken side). */
    public record Repair(String ref, String name, String broken, String brokenFor, List<String> seenIn, String basis,
                         List<String> sources, String verification) {
    }

    /**
     * What removed it elsewhere: a REPAIR (how it was repaired or replaced) with how it would work here when asked, or
     * an experience built to solve it ({@code kind} BUILT).
     */
    public record Removal(String ref, String kind, String name, String how, String pattern, String removed,
                          String outcome, List<String> seenIn, String basis, Adaptation adaptation, String mechanism,
                          String context, List<String> sources, String verification) {
    }

    /**
     * How a case would work here, as Helix said: what carries over and changes, what must hold, what may go wrong, and
     * whether the change keeps the mechanism that removed the pain ({@code mechanismKept} null when not said).
     */
    public record Adaptation(String ref, String fit, String why, List<String> changes, List<String> preconditions,
                             List<String> keeps, List<String> risks, Boolean mechanismKept, String mechanismWhy) {
    }

    /** The newest assembly: each step, the pains it says it removes, its capability's standing. */
    public record Design(String assemblyRef, Long version, String state, List<Step> steps, List<String> painsNoStepRemoves,
                         List<String> stepsRemovingNoPain, List<String> painsNotTied) {
    }

    /** {@code how}: the mechanism the step's author claims for the pains it removes (V174); an intention. */
    public record Step(String key, String capability, boolean gap, String standing, boolean guaranteed,
                       List<String> removes, String how) {
    }

    // ── reading ───────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Chain read(String reference, CallerIdentity caller) {
        if (caller.isAgent()) {
            throw new RefusedException("CHAIN_IS_FOR_PEOPLE", 403,
                    "The evidence chain is read by a person reviewing why an experience is designed as it is, not by "
                            + "an agent.", "Read the experience and its blueprint; they carry what an agent is given.");
        }
        var e = experiences.require(reference);
        var visible = versions.findByExperienceIdOrderByVersionAsc(e.getId()).stream()
                .filter(v -> caller.mayRead(v.getClassification())
                        && (v.getState() != LifecycleState.PROPOSED || caller.mayReadProposals()))
                .toList();
        if (visible.isEmpty()) {
            throw new ExperienceNotFoundException(reference);
        }
        var newest = visible.getLast();
        var design = design(e);
        var pains = new ArrayList<PainChain>();
        for (var row : pains(e)) {
            pains.add(painChain(row, design, e.getPublicId(), caller));
        }
        var designView = design == null ? null : design.view(pains.stream().map(PainChain::ref).toList());
        var links = new LinkedHashMap<String, Boolean>();
        links.put("EXPRESSED_PAIN", !pains.isEmpty());
        links.put("CORE_ASSESSMENT", !pains.isEmpty() && pains.stream().allMatch(p -> p.assessment() != null));
        links.put("RELATED_PAINS", !pains.isEmpty() && pains.stream().allMatch(p -> !p.related().isEmpty()));
        links.put("COMPARABLE_BROKEN", !pains.isEmpty() && pains.stream().allMatch(p -> !p.broken().isEmpty()));
        links.put("REMOVED_ELSEWHERE", !pains.isEmpty() && pains.stream().allMatch(p -> !p.removedBy().isEmpty()));
        links.put("PROPOSED_EXPERIENCE", designView != null && !pains.isEmpty()
                && pains.stream().allMatch(p -> !p.removedInSteps().isEmpty()));
        links.put("REQUIRED_CAPABILITIES", designView != null && !designView.steps().isEmpty()
                && designView.steps().stream().allMatch(Step::guaranteed));
        var chain = new Chain(e.getPublicId(), newest.getVersion(), newest.getName(), newest.getState().name(),
                List.copyOf(pains), designView, links, breaks(pains, designView));
        var detail = new LinkedHashMap<String, Object>();
        detail.put("pains", pains.size());
        detail.put("breaks", chain.breaks().size());
        audit.recordRead(caller, ACTION_READ, AuditService.OBJECT_EXPERIENCE_VERSION, null, e.getPublicId(), null,
                detail);
        return chain;
    }

    /** The pains tied to the experience (pain relationships proposed or confirmed), each with its newest version. */
    private List<Map<String, Object>> pains(Experience e) {
        return jdbc.queryForList("""
                select p.public_id as ref, v.version, v.state, v.area_code, v.statement, v.classification,
                       array_agg(distinct r.relation_type || ':' || r.state) as tied
                from pain_relationship r
                join pain p on p.id = r.pain_id
                join pain_version v on v.pain_id = p.id
                 and v.version = (select max(x.version) from pain_version x where x.pain_id = p.id)
                where r.experience_id = ? and r.state in ('PROPOSED', 'CONFIRMED')
                  and p.archived_at is null and p.merged_into is null
                group by p.public_id, v.version, v.state, v.area_code, v.statement, v.classification
                order by (v.state = 'CONFIRMED') desc, p.public_id""", e.getId());
    }

    private PainChain painChain(Map<String, Object> row, DesignRows design, String experienceRef,
                                CallerIdentity caller) {
        var ref = String.valueOf(row.get("ref"));
        var classification = Classification.valueOf(String.valueOf(row.get("classification")));
        var withheld = !caller.mayRead(classification);
        var tied = new ArrayList<String>();
        if (row.get("tied") instanceof java.sql.Array a) {
            try {
                for (var t : (Object[]) a.getArray()) {
                    tied.add(String.valueOf(t));
                }
            } catch (java.sql.SQLException unread) {
                // the ties are shown as none rather than the chain refused
            }
        }
        var related = withheld ? List.<Related>of() : related(ref, caller);
        var repairs = withheld ? List.<Map<String, Object>>of() : suggestions(ref, "REPAIR");
        var adaptations = new LinkedHashMap<String, Adaptation>();
        if (!withheld) {
            for (var a : suggestions(ref, "ADAPTATION")) {
                var d = detail(a);
                var kept = d.path("mechanismKept");
                adaptations.putIfAbsent(text(d, "adapts"), new Adaptation(String.valueOf(a.get("public_id")),
                        text(d, "fit"), text(d, "why"), changes(d), strings(d.path("preconditions")),
                        strings(d.path("keeps")), strings(d.path("risks")),
                        kept.isBoolean() ? kept.asBoolean() : null, text(d, "mechanismWhy")));
            }
        }
        var broken = new ArrayList<Repair>();
        var removed = new ArrayList<Removal>();
        for (var r : repairs) {
            var d = detail(r);
            var sug = String.valueOf(r.get("public_id"));
            var seen = seenIn(r);
            if (text(d, "broken") != null) {
                broken.add(new Repair(sug, text(d, "name"), text(d, "broken"), text(d, "brokenFor"), seen,
                        text(d, "basis"), sources(d.path("sources")), UNVERIFIED));
            }
            if (text(d, "repair") != null) {
                removed.add(new Removal(sug, "REPAIR", text(d, "name"), text(d, "repair"), text(d, "pattern"),
                        text(d, "removed"), text(d, "outcome"), seen, text(d, "basis"), adaptations.get(sug),
                        text(d, "mechanism"), text(d, "context"), sources(d.path("sources")), UNVERIFIED));
            }
        }
        if (!withheld) {
            for (var b : jdbc.queryForList("""
                    select public_id, text, detail::text as detail, seen_in::text as seen_in from helix_suggestion
                    where detail->>'builtToSolve' = ? and kind = 'EXPERIENCE' order by public_id""", ref)) {
                var d = detail(b);
                removed.add(new Removal(String.valueOf(b.get("public_id")), "BUILT", String.valueOf(b.get("text")),
                        text(d, "howItWorks"), text(d, "transactionPattern"), null, null, seenIn(b), text(d, "basis"),
                        null, null, null, sources(d.path("sources")), UNVERIFIED));
            }
        }
        return new PainChain(ref, ((Number) row.get("version")).longValue(), String.valueOf(row.get("state")),
                String.valueOf(row.get("area_code")), withheld ? null : String.valueOf(row.get("statement")), withheld,
                List.copyOf(tied), withheld ? null : assessment(ref), related, List.copyOf(broken),
                List.copyOf(removed), design == null ? List.of() : design.stepsRemoving(ref),
                relief(ref, design == null ? List.of() : design.stepsRemoving(ref), experienceRef));
    }

    /** Intended, implemented and measured, each from its own record. */
    private Relief relief(String painRef, List<String> intended, String experienceRef) {
        var built = jdbc.queryForList("""
                select public_id from build_request where experience_public_id = ? and state in ('BUILT', 'LIVE')
                order by public_id""", String.class, experienceRef);
        var measured = jdbc.query("""
                select public_id, build_request, relief from build_outcome
                where experience_public_id = ? and pain_public_id = ? and state = 'CONFIRMED' order by public_id""",
                (rs, n) -> new Measured(rs.getString(1), rs.getString(2), rs.getString(3)), experienceRef, painRef);
        return new Relief(List.copyOf(intended), List.copyOf(built), List.copyOf(measured));
    }

    private Assessment assessment(String painRef) {
        var rows = jdbc.queryForList("""
                select r.public_id, s.object_version, s.weight::text as weight from enrichment_suggestion s
                join enrichment_request r on r.id = s.request_id
                where s.object_kind = 'PAIN_WEIGHT' and s.object_ref = ?
                order by s.created_at desc limit 1""", painRef);
        if (rows.isEmpty()) {
            return null;
        }
        var row = rows.getFirst();
        var w = json.readTree(String.valueOf(row.get("weight")));
        return new Assessment(String.valueOf(row.get("public_id")), ((Number) row.get("object_version")).longValue(),
                w.path("real").isBoolean() ? w.path("real").asBoolean() : null,
                w.path("core").isBoolean() ? w.path("core").asBoolean() : null, text(w, "importance"),
                reason(w.path("whyReal")), reason(w.path("whyCore")), text(w, "reasoning"));
    }

    private static Reason reason(JsonNode node) {
        if (!node.isObject()) {
            return null;
        }
        var words = text(node, "why") != null ? text(node, "why") : text(node, "text");
        return words == null && text(node, "basis") == null ? null : new Reason(words, text(node, "basis"));
    }

    private List<Related> related(String painRef, CallerIdentity caller) {
        var out = new ArrayList<Related>(jdbc.query("""
                select kind, related_text, related_pain_ref, suggestion_ref, source_ref from pain_relation
                where pain_ref = ? order by kind desc, created_at, related_text""",
                (rs, n) -> new Related(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5)), painRef));
        // Stage 2, part B (V176): pains on the record associated with this one by evidence, either way round, not
        // rejected — each a proposal, never an identity. The other pain's words are shown only within clearance.
        jdbc.query("""
                select a.kind, a.method, a.state, o.public_id as other, ov.statement, ov.classification
                from pain_association a
                join pain o on o.public_id = case when a.source_pain_ref = ? then a.target_pain_ref
                                                  else a.source_pain_ref end
                join pain_version ov on ov.pain_id = o.id
                 and ov.version = (select max(x.version) from pain_version x where x.pain_id = o.id)
                where (a.source_pain_ref = ? or a.target_pain_ref = ?) and a.state <> 'REJECTED'
                  and o.archived_at is null
                order by a.kind, o.public_id""", rs -> {
            var readable = caller.mayRead(Classification.valueOf(rs.getString("classification")));
            out.add(new Related(rs.getString("kind"), readable ? rs.getString("statement") : null,
                    rs.getString("other"), null, rs.getString("method") + ":" + rs.getString("state")));
        }, painRef, painRef, painRef);
        return List.copyOf(out);
    }

    private List<Map<String, Object>> suggestions(String painRef, String kind) {
        return jdbc.queryForList("""
                select public_id, text, detail::text as detail, seen_in::text as seen_in from helix_suggestion
                where detail->>'aboutPain' = ? and kind = ? order by public_id""", painRef, kind);
    }

    // ── the design ────────────────────────────────────────────────────────

    /** The newest assembly version's steps, as stored. */
    private record DesignRows(String assemblyRef, long version, String state, List<Map<String, Object>> steps,
                              CapabilityStandings standings) {

        List<String> stepsRemoving(String painRef) {
            return steps.stream().filter(s -> removes(s).contains(painRef)).map(s -> String.valueOf(s.get("node_key")))
                    .toList();
        }

        Design view(List<String> painRefs) {
            var out = new ArrayList<Step>();
            var removed = new LinkedHashSet<String>();
            var none = new ArrayList<String>();
            for (var s : steps) {
                var ref = String.valueOf(s.get("capability_ref"));
                var gap = Boolean.TRUE.equals(s.get("capability_gap")) || CapabilityStandings.isGapRef(ref);
                var status = gap ? CapabilityStandings.Status.GAP
                        : standings == null ? CapabilityStandings.Status.UNKNOWN : standings.of(ref).status();
                var removes = removes(s);
                removed.addAll(removes);
                if (removes.isEmpty()) {
                    none.add(String.valueOf(s.get("node_key")));
                }
                out.add(new Step(String.valueOf(s.get("node_key")), ref, gap, status.name(), status.guaranteed(),
                        removes, s.get("removes_how") == null ? null : String.valueOf(s.get("removes_how"))));
            }
            return new Design(assemblyRef, version, state, List.copyOf(out),
                    painRefs.stream().filter(p -> !removed.contains(p)).toList(), List.copyOf(none),
                    removed.stream().filter(p -> !painRefs.contains(p)).toList());
        }

        private static List<String> removes(Map<String, Object> step) {
            var out = new ArrayList<String>();
            if (step.get("removes_pains") instanceof java.sql.Array a) {
                try {
                    for (var p : (Object[]) a.getArray()) {
                        out.add(String.valueOf(p));
                    }
                } catch (java.sql.SQLException unread) {
                    // read as none
                }
            }
            return out;
        }
    }

    private DesignRows design(Experience e) {
        var heads = jdbc.queryForList("""
                select a.public_id, v.id, v.version, v.state from assembly a
                join assembly_version v on v.assembly_id = a.id
                where a.experience_id = ? and v.state <> 'REJECTED'
                order by v.version desc limit 1""", e.getId());
        if (heads.isEmpty()) {
            return null;
        }
        var head = heads.getFirst();
        var steps = jdbc.queryForList("""
                select node_key, capability_ref, capability_gap, removes_pains, removes_how from assembly_node
                where assembly_version_id = ? order by ordinal""", head.get("id"));
        return new DesignRows(String.valueOf(head.get("public_id")), ((Number) head.get("version")).longValue(),
                String.valueOf(head.get("state")), steps, standings.getIfAvailable());
    }

    // ── where it breaks ───────────────────────────────────────────────────

    static List<String> breaks(List<PainChain> pains, Design design) {
        var out = new ArrayList<String>();
        if (pains.isEmpty()) {
            out.add("No pain is tied to this experience: nothing says whose pain it removes.");
        }
        for (var p : pains) {
            if (p.withheld()) {
                continue;
            }
            if (p.assessment() == null) {
                out.add(p.ref() + ": not weighed — no core-pain assessment on the record.");
            } else if (!Boolean.TRUE.equals(p.assessment().real()) || !Boolean.TRUE.equals(p.assessment().core())) {
                out.add(p.ref() + ": Helix did not weigh it both real and core.");
            }
            if (p.related().isEmpty()) {
                out.add(p.ref() + ": no related pain on the record.");
            }
            if (p.broken().isEmpty()) {
                out.add(p.ref() + ": no comparable broken experience recorded.");
            }
            if (p.removedBy().isEmpty()) {
                out.add(p.ref() + ": nothing on the record says what removed this pain elsewhere.");
            } else if (p.removedBy().stream().noneMatch(r -> r.adaptation() != null)) {
                out.add(p.ref() + ": no case says how it would work here.");
            }
        }
        if (design == null) {
            out.add("No design: no assembly is composed for this experience.");
        } else {
            for (var p : design.painsNoStepRemoves()) {
                out.add(p + ": no step of " + design.assemblyRef() + " v" + design.version() + " says it removes it.");
            }
            for (var p : design.painsNotTied()) {
                out.add(p + ": a step of " + design.assemblyRef() + " v" + design.version() + " says it removes it, "
                        + "but it is not tied to this experience.");
            }
            for (var s : design.steps()) {
                if (!s.removes().isEmpty() && s.how() == null) {
                    out.add(s.key() + ": says it removes " + String.join(", ", s.removes()) + " but not how.");
                }
            }
            var promised = design.steps().stream().filter(s -> !s.guaranteed()).map(Step::key).toList();
            if (!promised.isEmpty()) {
                out.add(promised.size() + " of " + design.steps().size() + " steps rest on a capability not "
                        + "confirmed in ISC's register (promised, or a gap): " + String.join(", ", promised) + ".");
            }
        }
        return List.copyOf(out);
    }

    // ── small readers ─────────────────────────────────────────────────────

    private JsonNode detail(Map<String, Object> row) {
        return json.readTree(String.valueOf(row.get("detail")));
    }

    private List<String> seenIn(Map<String, Object> row) {
        var out = new ArrayList<String>();
        json.readTree(String.valueOf(row.get("seen_in"))).forEach(n -> out.add(n.asString("")));
        return out;
    }

    private static List<String> changes(JsonNode d) {
        var out = new ArrayList<String>();
        d.path("changes").forEach(c -> {
            var change = text(c, "change");
            if (change != null) {
                out.add(text(c, "because") == null ? change : change + " — because " + text(c, "because"));
            }
        });
        return out;
    }

    /** Each source as Helix named it: its title and where (url), as said — never checked. */
    private static List<String> sources(JsonNode node) {
        var out = new ArrayList<String>();
        node.forEach(n -> {
            if (n.isString() && !n.asString().isBlank()) {
                out.add(n.asString());
            } else if (n.isObject()) {
                var title = text(n, "title");
                var url = text(n, "url");
                if (title != null || url != null) {
                    out.add(title == null ? url : url == null ? title : title + " — " + url);
                }
            }
        });
        return out;
    }

    private static List<String> strings(JsonNode node) {
        var out = new ArrayList<String>();
        node.forEach(n -> {
            if (n.isString()) {
                out.add(n.asString());
            }
        });
        return out;
    }

    private static String text(JsonNode node, String key) {
        var v = node.path(key);
        return v.isString() && !v.asString().isBlank() ? v.asString() : null;
    }
}
