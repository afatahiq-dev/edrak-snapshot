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
 * The pains of the chain (ADR-100 part D): each version of each pain (what it superseded, and the conversation, the
 * Helix ask or the suggestion it came from when its origin names one), each confirmation, each link of a pain to the
 * experience, and each time a session heard the pain. Never the pain's words.
 */
@Component
@Order(10)
public class PainChainContributor implements ManufacturingChainContributor {

    private final JdbcTemplate jdbc;

    public PainChainContributor(JdbcTemplate jdbc) {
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
                select p.public_id, v.version, v.state, v.area_code, v.origin, v.origin_ref, v.supersedes_version,
                       v.classification, v.proposed_at, v.validated_at, v.validated_by
                  from pain p join pain_version v on v.pain_id = p.id
                 where p.public_id = any(?) order by p.public_id, v.version""", (Object) pains)) {
            var ref = str(r, "public_id");
            var version = lng(r, "version");
            var causes = new ArrayList<String>();
            var supersedes = lng(r, "supersedes_version");
            if (supersedes != null) {
                causes.add(ChainLink.pinned(ref, supersedes));
            } else if (version > 1) {
                causes.add(ChainLink.pinned(ref, version - 1));
            }
            causes.addAll(ChainLink.refsIn(str(r, "origin_ref")));
            var origin = str(r, "origin");
            var actor = "AGENT_CONVERSATION".equals(origin) ? "AGENT" : "SEED".equals(origin) ? "SYSTEM" : "PERSON";
            var session = ChainLink.refsIn(str(r, "origin_ref")).stream().filter(x -> x.startsWith("SES-"))
                    .findFirst().orElse(null);
            var c = classification(r, "classification");
            out.add(new ChainLink(at(r, "proposed_at"), ChainLink.PAIN_VERSION, ref, version,
                    "v" + version + " " + str(r, "state") + " · area " + str(r, "area_code") + " · origin " + origin,
                    causes, session, null, actor, c));
            if (r.get("validated_at") != null && !"REJECTED".equals(str(r, "state"))) {
                out.add(new ChainLink(at(r, "validated_at"), ChainLink.PAIN_CONFIRMED, ref, version,
                        "v" + version + " confirmed", List.of(ChainLink.pinned(ref, version)), null, null,
                        "PERSON", c));
            }
        }
        for (var r : jdbc.queryForList("""
                select r.public_id, p.public_id as pain, r.relation_type, r.state, r.origin, r.origin_ref,
                       r.proposed_at
                  from pain_relationship r join pain p on p.id = r.pain_id
                 where r.experience_id = ? order by r.public_id""", subject.experienceId())) {
            var causes = new ArrayList<String>();
            causes.add(str(r, "pain"));
            causes.addAll(ChainLink.refsIn(str(r, "origin_ref")));
            var actor = "AGENT_CONVERSATION".equals(str(r, "origin")) ? "AGENT" : "PERSON";
            out.add(ChainLink.of(at(r, "proposed_at"), ChainLink.PAIN_LINK, str(r, "public_id"), null,
                    str(r, "relation_type") + " " + str(r, "pain") + " → " + subject.experience() + " · "
                            + str(r, "state"), causes, actor));
        }
        for (var r : jdbc.queryForList("""
                select pain_public_id, pain_version, origin, agent_class, session_public_id, relation_type,
                       experience_ref, observed_at
                  from pain_observation where pain_public_id = any(?) or experience_ref = ?
                 order by observed_at, pain_public_id""", pains, subject.experience())) {
            var session = str(r, "session_public_id");
            out.add(new ChainLink(at(r, "observed_at"), ChainLink.PAIN_HEARD, str(r, "pain_public_id"),
                    lng(r, "pain_version"), "heard by " + str(r, "agent_class") + " · " + str(r, "origin")
                    + (r.get("relation_type") == null ? "" : " · " + str(r, "relation_type") + " " + str(r, "experience_ref")),
                    List.of(session, ChainLink.pinned(str(r, "pain_public_id"), lng(r, "pain_version"))), session, null,
                    "AGENT", null));
        }
        return out;
    }
}
