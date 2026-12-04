package com.isc.edrak.chain;

import com.isc.edrak.aspectauthority.gate.GateBindings;
import com.isc.edrak.aspectauthority.gate.GateVerdict;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.Order;
import tools.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

import static com.isc.edrak.chain.Rows.array;
import static com.isc.edrak.chain.Rows.at;
import static com.isc.edrak.chain.Rows.classification;
import static com.isc.edrak.chain.Rows.lng;
import static com.isc.edrak.chain.Rows.str;

/**
 * The design and its governance in the chain (ADR-100 part D): the experience's versions and confirmations, its
 * decision records, the decisions on the record with the evidence they cite (V143), its assemblies (ASM-), its
 * capability gaps (GAP-) and what was decided about them, the constitutional gate's verdicts (CGV-), its blueprint's
 * versions (BLP-, with what changed each) and the build requests that cite them (BLD-).
 *
 * <p>A gate verdict bound to the chosen design (ADR-102 A, V162) is caused by what it was reached on: the experience
 * version, the design and the round judged ({@code DAL-…@round}), the pain version that round answers, the blueprint
 * version newest when it was evaluated, and each principle and vision statement it judged ({@code PRN-…@version});
 * its summary says whether that binding still holds.
 */
@Component
@Order(50)
public class DesignChainContributor implements ManufacturingChainContributor {

    private final JdbcTemplate jdbc;
    private final ObjectProvider<GateBindings> bindings;
    private final ObjectMapper json;

    public DesignChainContributor(JdbcTemplate jdbc, ObjectProvider<GateBindings> bindings, ObjectMapper json) {
        this.jdbc = jdbc;
        this.bindings = bindings;
        this.json = json;
    }

    @Override
    public List<ChainLink> links(ChainSubject subject) {
        var out = new ArrayList<ChainLink>();
        var exp = subject.experience();
        var id = subject.experienceId();

        for (var r : jdbc.queryForList("""
                select version, state, origin, origin_ref, supersedes_version, classification, created_at, validated_at
                  from experience_version where experience_id = ? order by version""", id)) {
            var version = lng(r, "version");
            var causes = new ArrayList<String>();
            if (r.get("supersedes_version") != null) {
                causes.add(ChainLink.pinned(exp, lng(r, "supersedes_version")));
            } else if (version > 1) {
                causes.add(ChainLink.pinned(exp, version - 1));
            }
            causes.addAll(ChainLink.refsIn(str(r, "origin_ref")));
            var c = classification(r, "classification");
            out.add(new ChainLink(at(r, "created_at"), ChainLink.EXPERIENCE_VERSION, exp, version,
                    "v" + version + " " + str(r, "state") + (r.get("origin") == null ? "" : " · origin " + str(r, "origin")),
                    causes, null, null, "EXTERNAL_AGENT".equals(str(r, "origin")) ? "HELIX" : "PERSON", c));
            if (r.get("validated_at") != null && !"REJECTED".equals(str(r, "state"))) {
                out.add(new ChainLink(at(r, "validated_at"), ChainLink.EXPERIENCE_CONFIRMED, exp, version,
                        "v" + version + " confirmed", List.of(ChainLink.pinned(exp, version)), null, null, "PERSON", c));
            }
        }

        for (var r : jdbc.queryForList("""
                select public_id, state, knowledge_refs, classification, created_at from decision_record
                 where experience_id = ? order by created_at, public_id""", id)) {
            var causes = new ArrayList<String>();
            causes.add(exp);
            causes.addAll(ChainLink.refsIn(r.get("knowledge_refs") instanceof java.sql.Array a ? arrayText(a) : null));
            out.add(new ChainLink(at(r, "created_at"), ChainLink.DECISION_RECORD, str(r, "public_id"), null,
                    "decision record · " + str(r, "state"), causes, null, null, "PERSON",
                    classification(r, "classification")));
        }

        for (var r : jdbc.queryForList("""
                select a.public_id, v.version, v.experience_version, v.state, v.valid, v.created_at, v.classification
                  from assembly a join assembly_version v on v.assembly_id = a.id
                 where a.experience_id = ? order by v.version""", id)) {
            var version = lng(r, "version");
            var causes = new ArrayList<String>();
            causes.add(ChainLink.pinned(exp, lng(r, "experience_version")));
            if (version > 1) {
                causes.add(ChainLink.pinned(str(r, "public_id"), version - 1));
            }
            out.add(new ChainLink(at(r, "created_at"), ChainLink.ASSEMBLY_VERSION, str(r, "public_id"), version,
                    "v" + version + " " + str(r, "state") + (Boolean.TRUE.equals(r.get("valid")) ? " · valid" : " · not valid")
                            + " · for " + exp + " v" + lng(r, "experience_version"), causes, null, null, "PERSON",
                    classification(r, "classification")));
        }

        for (var r : jdbc.queryForList("""
                select public_id, step_key, capability_ref, assembly_public_id, assembly_version, state, route,
                       created_at, decided_at, classification
                  from capability_gap where experience_id = ? order by created_at, public_id""", id)) {
            var ref = str(r, "public_id");
            var causes = new ArrayList<String>();
            causes.add(r.get("assembly_public_id") == null ? exp
                    : ChainLink.pinned(str(r, "assembly_public_id"), lng(r, "assembly_version")));
            var c = classification(r, "classification");
            out.add(new ChainLink(at(r, "created_at"), ChainLink.GAP, ref, null,
                    "step " + str(r, "step_key") + " · " + str(r, "state"), causes, null, null, "EDRAKQI", c));
            if (r.get("decided_at") != null) {
                out.add(new ChainLink(at(r, "decided_at"), ChainLink.GAP_DECIDED, ref, null,
                        str(r, "state") + (r.get("route") == null ? "" : " · " + str(r, "route")), List.of(ref), null,
                        null, "PERSON", c));
            }
        }

        var standings = bindings.getIfAvailable();
        // What the record would bind now, read once for every verdict of the experience.
        GateBindings.Now now = null;
        for (var r : jdbc.queryForList("""
                select public_id, experience_version, verdict, dry_run, evaluated_at, binding::text as binding
                  from constitutional_gate_verdict where experience_public_id = ? order by evaluated_at, public_id""", exp)) {
            var causes = new ArrayList<String>();
            causes.add(ChainLink.pinned(exp, lng(r, "experience_version")));
            var summary = new StringBuilder(str(r, "verdict") + " on " + exp + " v" + lng(r, "experience_version"));
            GateVerdict.Binding bound = null;
            var unreadable = false;
            if (r.get("binding") != null) {
                try {
                    bound = json.readValue(str(r, "binding"), GateVerdict.Binding.class);
                } catch (RuntimeException broken) {
                    // One verdict's binding that cannot be read degrades its own link, never the whole chain.
                    unreadable = true;
                }
            }
            if (bound != null) {
                // What it was reached on (ADR-102 A): each a cause the chain resolves.
                if (bound.designAt() != null) {
                    causes.add(bound.designAt());
                }
                if (bound.painAt() != null) {
                    causes.add(bound.painAt());
                }
                if (bound.blueprintRef() != null) {
                    causes.add(ChainLink.pinned(bound.blueprintRef(), bound.blueprintVersion()));
                }
                (bound.constitutionEntries() == null ? List.<GateVerdict.ConstitutionEntry>of()
                        : bound.constitutionEntries()).stream()
                        .filter(e -> e.judged() && e.at() != null).map(GateVerdict.ConstitutionEntry::at)
                        .forEach(causes::add);
                // ADR-103 G (audit D-9): the evidence the gate read (KN-, DEC-) and the decision the design's choice
                // was recorded as: evidence → gate and authority → gate.
                (bound.evidence() == null ? List.<String>of() : bound.evidence()).stream()
                        .filter(x -> x != null && ChainLink.PUBLIC_ID.matcher(x).matches()).forEach(causes::add);
                var decision = bound.decisionRef();
                if (decision == null && bound.designRef() != null) {
                    // Bound before the decision was recorded on the binding: the design's decision as it stands.
                    decision = jdbc.queryForList("select decision_ref from design_alternative where public_id = ?",
                            String.class, bound.designRef()).stream().filter(java.util.Objects::nonNull).findFirst()
                            .orElse(null);
                }
                if (decision != null) {
                    causes.add(decision);
                }
                summary.append(" · ").append(bound.designAt() == null ? "no design" : "design " + bound.designAt());
                if (bound.constitution() != null) {
                    summary.append(" · constitution ").append(bound.constitution(), 0,
                            Math.min(12, bound.constitution().length()));
                }
            }
            if (unreadable) {
                summary.append(" · binding unreadable");
            } else if (standings != null) {
                if (now == null) {
                    now = standings.now(exp);
                }
                var verdict = new GateVerdict(str(r, "public_id"), exp, lng(r, "experience_version"),
                        GateVerdict.Verdict.valueOf(str(r, "verdict")), List.of(), List.of(), List.of(), List.of(),
                        GateVerdict.AdviceStatus.NOT_ASKED, null, null, null, null, bound, null);
                summary.append(" · ").append(standings.standing(verdict, now).state().name().toLowerCase(java.util.Locale.ROOT)
                        .replace('_', ' '));
            }
            summary.append(Boolean.TRUE.equals(r.get("dry_run")) ? " · dry run" : "");
            out.add(ChainLink.of(at(r, "evaluated_at"), ChainLink.GATE_VERDICT, str(r, "public_id"), null,
                    summary.toString(), causes, "EDRAKQI"));
        }

        for (var r : jdbc.queryForList("""
                select b.public_id, v.version, v.experience_version, v.assembly_public_id, v.assembly_version,
                       v.gate_verdict_ref, v.content_sha256, v.created_at,
                       v.content -> 'changedBecause' -> 'refs' as because,
                       v.content -> 'changedBecause' -> 'sections' as sections
                  from experience_blueprint b join experience_blueprint_version v on v.blueprint_id = b.id
                 where b.experience_id = ? order by v.version""", id)) {
            var ref = str(r, "public_id");
            var version = lng(r, "version");
            var causes = new ArrayList<String>();
            causes.add(ChainLink.pinned(exp, lng(r, "experience_version")));
            if (r.get("assembly_public_id") != null) {
                causes.add(ChainLink.pinned(str(r, "assembly_public_id"), lng(r, "assembly_version")));
            }
            if (r.get("gate_verdict_ref") != null) {
                causes.add(str(r, "gate_verdict_ref"));
            }
            if (version > 1) {
                causes.add(ChainLink.pinned(ref, version - 1));
            }
            causes.addAll(versioned(str(r, "because")));
            var changed = r.get("sections") == null ? "" : String.valueOf(r.get("sections"))
                    .replaceAll("[\\[\\]\"\\s]", "").replace(",", ", ");
            var sections = changed.isEmpty() ? "" : " · changed " + changed;
            out.add(ChainLink.of(at(r, "created_at"), ChainLink.BLUEPRINT_VERSION, ref, version,
                    "v" + version + " · sha256 " + str(r, "content_sha256").substring(0, 12) + sections, causes, "PERSON"));
        }

        for (var r : jdbc.queryForList("""
                select public_id, experience_version, blueprint_public_id, blueprint_version, gate_verdict_ref, state,
                       gate_outcome, issued_at
                  from build_request where experience_public_id = ? order by issued_at, public_id""", exp)) {
            var causes = new ArrayList<String>();
            causes.add(r.get("blueprint_public_id") != null
                    ? ChainLink.pinned(str(r, "blueprint_public_id"), lng(r, "blueprint_version"))
                    : ChainLink.pinned(exp, lng(r, "experience_version")));
            if (r.get("gate_verdict_ref") != null) {
                causes.add(str(r, "gate_verdict_ref"));
            }
            out.add(ChainLink.of(at(r, "issued_at"), ChainLink.BUILD_REQUEST, str(r, "public_id"), null,
                    str(r, "state") + (r.get("gate_outcome") == null ? "" : " · gate " + str(r, "gate_outcome")), causes,
                    "PERSON"));
        }

        // The decisions on the record about any of the above, with the evidence each cites (V143).
        var refs = new ArrayList<>(subject.relevant());
        for (var r : jdbc.queryForList("""
                select d.object_type, d.object_public_id, d.object_version, d.action, d.actor_type, d.under_rule_ref,
                       d.supporting_evidence::text as supporting, d.contradicting_evidence::text as contradicting,
                       jsonb_array_length(d.supporting_evidence) as n_supporting,
                       jsonb_array_length(d.contradicting_evidence) as n_contradicting, d.decided_at
                  from decision_evidence d
                 where d.object_public_id = any(?)
                    or d.object_public_id in (select public_id from pain_contest where pain_public_id = any(?))
                    or d.object_public_id in (select public_id from capability_gap where experience_id = ?)
                    or d.object_public_id in (select public_id from assembly where experience_id = ?)
                    or d.object_public_id in (select public_id from decision_record where experience_id = ?)
                 order by d.decided_at, d.object_public_id""", array(refs), array(subject.pains()), id, id, id)) {
            var object = str(r, "object_public_id");
            var causes = new ArrayList<String>();
            causes.add(ChainLink.pinned(object, versionedPrefix(object) ? lng(r, "object_version") : null));
            causes.addAll(ChainLink.refsIn(str(r, "supporting")));
            causes.addAll(ChainLink.refsIn(str(r, "contradicting")));
            if (r.get("under_rule_ref") != null) {
                causes.addAll(ChainLink.refsIn(str(r, "under_rule_ref")));
            }
            var actor = str(r, "actor_type");
            out.add(ChainLink.of(at(r, "decided_at"), ChainLink.DECISION, object, lng(r, "object_version"),
                    str(r, "object_type") + " " + str(r, "action")
                            + (r.get("under_rule_ref") == null ? "" : " under " + str(r, "under_rule_ref"))
                            + " · " + lng(r, "n_supporting") + " supporting, " + lng(r, "n_contradicting") + " contradicting",
                    causes, "AGENT".equals(actor) ? "AGENT" : "SYSTEM".equals(actor) ? "SYSTEM" : "PERSON"));
        }
        return out;
    }

    /** The refs a blueprint's changedBecause names, versions kept ({@code PAIN-…@2}). */
    static List<String> versioned(String jsonArray) {
        var out = new ArrayList<String>();
        if (jsonArray == null) {
            return out;
        }
        var m = java.util.regex.Pattern.compile("[A-Z]{2,5}-[0-9]{8}(@[0-9]+)?").matcher(jsonArray);
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    private static boolean versionedPrefix(String ref) {
        return ref != null && (ref.startsWith("PAIN-") || ref.startsWith("EXP-") || ref.startsWith("ASM-"));
    }

    private static String arrayText(java.sql.Array a) {
        try {
            return java.util.Arrays.toString((Object[]) a.getArray());
        } catch (java.sql.SQLException unreadable) {
            return null;
        }
    }
}
