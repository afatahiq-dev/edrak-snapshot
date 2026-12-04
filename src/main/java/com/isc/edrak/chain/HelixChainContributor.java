package com.isc.edrak.chain;

import org.springframework.core.annotation.Order;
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
 * Helix in the chain (ADR-100 part D; ADR-053): each ask (ENR-) with what it was about and where it was asked from,
 * its answer, each suggestion it filed (SUG-, an ALTERNATIVE, CHALLENGE or EXPERIMENT among them) and what came of each
 * one in a conversation. Never Helix's words.
 */
@Component
@Order(20)
public class HelixChainContributor implements ManufacturingChainContributor {

    private final JdbcTemplate jdbc;

    public HelixChainContributor(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<ChainLink> links(ChainSubject subject) {
        var out = new ArrayList<ChainLink>();
        if (!subject.enrichments().isEmpty()) {
            for (var r : jdbc.queryForList("""
                    select r.public_id, r.kind, r.trigger, r.status, r.requested_at, r.finished_at, r.experience_version,
                           e.public_id as experience, r.input ->> 'painRef' as pain, r.input ->> 'painVersion' as pain_version,
                           r.input ->> 'sessionRef' as session, o.public_id as retry_of,
                           r.proposed_experiences + r.proposed_pains + r.proposed_knowledge as proposed,
                           (select count(*) from helix_suggestion s where s.enrichment_ref = r.public_id) as suggestions
                      from enrichment_request r
                      left join experience e on e.id = r.experience_id
                      left join enrichment_request o on o.id = r.retry_of
                     where r.public_id = any(?) order by r.requested_at, r.public_id""",
                    (Object) array(subject.enrichments()))) {
                var ref = str(r, "public_id");
                var causes = new ArrayList<String>();
                if (r.get("pain") != null) {
                    causes.add(ChainLink.pinned(str(r, "pain"), parse(str(r, "pain_version"))));
                }
                if (r.get("experience") != null) {
                    causes.add(ChainLink.pinned(str(r, "experience"), lng(r, "experience_version")));
                }
                var session = ChainLink.refsIn(str(r, "session")).stream().findFirst().orElse(null);
                if (session != null) {
                    causes.add(session);
                }
                if (r.get("retry_of") != null) {
                    causes.add(str(r, "retry_of"));
                }
                if (causes.isEmpty()) {
                    causes.add(ChainLink.rule(str(r, "trigger") + "_" + str(r, "kind")));
                }
                var trigger = str(r, "trigger");
                out.add(new ChainLink(at(r, "requested_at"), ChainLink.HELIX_ASK, ref, null,
                        str(r, "kind") + " asked · " + trigger, causes, session, null,
                        "PERSON".equals(trigger) ? "PERSON" : "EDRAKQI", null));
                if (r.get("finished_at") != null) {
                    out.add(new ChainLink(at(r, "finished_at"), ChainLink.HELIX_ANSWER, ref, null,
                            str(r, "kind") + " " + str(r, "status") + " · " + lng(r, "suggestions") + " suggestion(s), "
                                    + lng(r, "proposed") + " proposal(s)", List.of(ref), session, null, "HELIX", null));
                }
            }
        }
        if (!subject.suggestions().isEmpty()) {
            var sugs = array(subject.suggestions());
            for (var r : jdbc.queryForList("""
                    select public_id, kind, enrichment_ref, experience_ref, detail ->> 'aboutPain' as about_pain,
                           detail ->> 'painVersion' as pain_version, legacy_object_ref, classification, created_at
                      from helix_suggestion where public_id = any(?) order by created_at, public_id""", (Object) sugs)) {
                var causes = new ArrayList<String>();
                causes.add(str(r, "enrichment_ref"));
                var about = str(r, "about_pain");
                var summary = str(r, "kind") + (about == null ? "" : " about " + about)
                        + (r.get("legacy_object_ref") == null ? "" : " · filed as " + str(r, "legacy_object_ref"));
                out.add(new ChainLink(at(r, "created_at"), ChainLink.HELIX_SUGGESTION, str(r, "public_id"), null,
                        summary, causes, null, null, "HELIX", classification(r, "classification")));
            }
            for (var r : jdbc.queryForList("""
                    select suggestion_public_id, outcome, session_public_id, turn_ref, resulting_ref, agent_id, recorded_at
                      from helix_suggestion_outcome where suggestion_public_id = any(?)
                     order by recorded_at, suggestion_public_id""", (Object) sugs)) {
                var session = str(r, "session_public_id");
                var turn = str(r, "turn_ref");
                var causes = new ArrayList<String>();
                causes.add(str(r, "suggestion_public_id"));
                if (session != null && turn != null) {
                    causes.add(ChainLink.turnOf(session, turn));
                } else if (session != null) {
                    causes.add(session);
                }
                out.add(new ChainLink(at(r, "recorded_at"), ChainLink.SUGGESTION_OUTCOME, str(r, "suggestion_public_id"),
                        null, str(r, "outcome") + (r.get("resulting_ref") == null ? "" : " → " + str(r, "resulting_ref")),
                        causes, session, turn, r.get("agent_id") == null ? "PERSON" : "AGENT", null));
            }
        }
        return out;
    }

    private static Long parse(String version) {
        try {
            return version == null ? null : Long.valueOf(version.strip());
        } catch (NumberFormatException notOne) {
            return null;
        }
    }
}
