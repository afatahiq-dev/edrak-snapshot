package com.isc.edrak.chain;

import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

import static com.isc.edrak.chain.Rows.array;
import static com.isc.edrak.chain.Rows.at;
import static com.isc.edrak.chain.Rows.lng;
import static com.isc.edrak.chain.Rows.str;

/**
 * Contests and core rulings in the chain (ADR-100 part D; V147, V151): each contest of one of the experience's pains,
 * what it rests on (the weighing, the references it cites), the expert's response and the second person's decision;
 * each core ruling and the ruling it superseded. The whole history, not only what is still open. Never anyone's words:
 * the reason, the response and the rationale stay on the contest.
 */
@Component
@Order(40)
public class ContestChainContributor implements ManufacturingChainContributor {

    private final JdbcTemplate jdbc;

    public ContestChainContributor(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<ChainLink> links(ChainSubject subject) {
        var out = new ArrayList<ChainLink>();
        if (subject.pains().isEmpty()) {
            return out;
        }
        var pains = array(subject.pains());
        for (var r : jdbc.queryForList("""
                select public_id, pain_public_id, pain_version, source, enrichment_ref, evidence::text as evidence, state,
                       opened_at, responded_at, position, response_evidence::text as response_evidence, decided_at,
                       decided_without_response, resolved_at
                  from pain_contest where pain_public_id = any(?) order by opened_at, public_id""", (Object) pains)) {
            var ref = str(r, "public_id");
            var pain = ChainLink.pinned(str(r, "pain_public_id"), lng(r, "pain_version"));
            var causes = new ArrayList<String>();
            causes.add(pain);
            if (r.get("enrichment_ref") != null) {
                causes.add(str(r, "enrichment_ref"));
            }
            causes.addAll(ChainLink.refsIn(str(r, "evidence")));
            var helix = "HELIX".equals(str(r, "source"));
            out.add(ChainLink.of(at(r, "opened_at"), ChainLink.CONTEST, ref, null,
                    str(r, "source") + " contests " + pain + " · now " + str(r, "state"), causes,
                    helix ? "HELIX" : "PERSON"));
            if (r.get("responded_at") != null) {
                var rc = new ArrayList<String>();
                rc.add(ref);
                rc.addAll(ChainLink.refsIn(str(r, "response_evidence")));
                out.add(ChainLink.of(at(r, "responded_at"), ChainLink.CONTEST_RESPONSE, ref, null,
                        "expert " + str(r, "position"), rc, "PERSON"));
            }
            var state = str(r, "state");
            if (!"OPEN".equals(state) && !"RESPONDED".equals(state)) {
                var when = r.get("decided_at") != null ? at(r, "decided_at") : at(r, "resolved_at");
                out.add(ChainLink.of(when, ChainLink.CONTEST_DECISION, ref, null, state
                        + (Boolean.TRUE.equals(r.get("decided_without_response")) ? " · without the expert's response" : ""),
                        List.of(ref), "PERSON"));
            }
        }
        for (var r : jdbc.queryForList("""
                select c.public_id, c.pain_public_id, c.pain_version, c.core, c.ruled_at, c.superseded_by,
                       (select p.public_id from pain_core_ruling p where p.superseded_by = c.public_id limit 1) as replaced
                  from pain_core_ruling c where c.pain_public_id = any(?) order by c.ruled_at, c.public_id""",
                (Object) pains)) {
            var causes = new ArrayList<String>();
            causes.add(ChainLink.pinned(str(r, "pain_public_id"), lng(r, "pain_version")));
            if (r.get("replaced") != null) {
                causes.add(str(r, "replaced"));
            }
            out.add(ChainLink.of(at(r, "ruled_at"), ChainLink.CORE_RULING, str(r, "public_id"), null,
                    (Boolean.TRUE.equals(r.get("core")) ? "core" : "not core") + " · " + str(r, "pain_public_id") + " v"
                            + lng(r, "pain_version") + (r.get("superseded_by") == null ? " · live"
                            : " · superseded by " + str(r, "superseded_by")), causes, "PERSON"));
        }
        return out;
    }
}
