package com.isc.edrak.chain;

import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static com.isc.edrak.chain.Rows.array;
import static com.isc.edrak.chain.Rows.at;
import static com.isc.edrak.chain.Rows.classification;
import static com.isc.edrak.chain.Rows.lng;
import static com.isc.edrak.chain.Rows.str;

/**
 * The outcome and the design in the chain (ADR-100 parts C and E; V159).
 *
 * <ul>
 *   <li>{@value #OUTCOME_PAIN_LINK}: an OPL- saying which outcome (OUT-) relieves which pain as worded in one version,
 *       caused by the outcome, the pain version ({@code PAIN-…@n}) and what its proposer named; and
 *       {@value #OUTCOME_PAIN_LINK_DECIDED}, the person's confirmation or rejection;</li>
 *   <li>{@link ChainLink#DESIGN_ALTERNATIVE}, three shapes for each DAL- of the experience:
 *     <ul>
 *       <li>filed (no version): caused by what it was drafted from — the SUG- ALTERNATIVE, the SOL-, TXP- or ASM- it
 *           rests on, the outcome, the set-aside DAL- it reopens;</li>
 *       <li>each comparison round (version = the round): caused by the pain version it was compared against
 *           ({@code PAIN-…@n}), the experience version ({@code EXP-…@n}), the round before ({@code DAL-…@n-1}) or the
 *           filing, and the references the round names;</li>
 *       <li>the person's decision (no version, at the moment decided): CHOSEN, SET_ASIDE or WITHDRAWN, caused by the
 *           round it was decided on ({@code DAL-…@n}), the decision record the choice wrote (DEC-) and, for one set
 *           aside because another was chosen, that one.</li>
 *     </ul></li>
 * </ul>
 * The blueprint's provenance takes the DESIGN_ALTERNATIVE links. Never a name, a description, a statement or a reason:
 * basis, rounds, facet counts, gaps and states.
 */
@Component
@Order(55)
public class DesignAlternativeChainContributor implements ManufacturingChainContributor {

    public static final String OUTCOME_PAIN_LINK = "OUTCOME_PAIN_LINK";
    public static final String OUTCOME_PAIN_LINK_DECIDED = "OUTCOME_PAIN_LINK_DECIDED";

    private static final Pattern DAL = Pattern.compile("^(DAL-[0-9]{8})(?:@([0-9]+))?$");
    private static final Pattern OPL = Pattern.compile("^OPL-[0-9]{8}$");
    private static final Pattern DAL_REF = Pattern.compile("DAL-[0-9]{8}");

    private final JdbcTemplate jdbc;

    public DesignAlternativeChainContributor(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<ChainLink> links(ChainSubject subject) {
        var out = new ArrayList<ChainLink>();
        if (!subject.pains().isEmpty()) {
            outcomeLinks(subject, out);
        }
        var alternatives = jdbc.queryForList("""
                select a.id, a.public_id, a.basis, a.outcome_ref, a.pain_ref,
                       array_to_string(a.rests_on, ' ') as rests_on, array_to_string(a.caused_by, ' ') as caused_by,
                       (select count(*) from jsonb_array_elements(a.capabilities) c
                         where not coalesce((c ->> 'registered')::boolean, false)) as unregistered,
                       a.classification, a.state, a.proposed_by_type, a.proposed_at, a.decided_at, a.decision_reason,
                       a.decision_ref
                  from design_alternative a where a.experience_ref = ? order by a.proposed_at, a.public_id""",
                subject.experience());
        for (var a : alternatives) {
            var ref = str(a, "public_id");
            var c = classification(a, "classification");
            var proposer = actor(str(a, "proposed_by_type"));
            var filed = new ArrayList<String>();
            filed.addAll(ChainLink.refsIn(str(a, "caused_by")));
            filed.addAll(ChainLink.refsIn(str(a, "rests_on")));
            if (a.get("outcome_ref") != null) {
                filed.add(str(a, "outcome_ref"));
            }
            if (filed.isEmpty()) {
                filed.add(subject.experience());
            }
            out.add(new ChainLink(at(a, "proposed_at"), ChainLink.DESIGN_ALTERNATIVE, ref, null,
                    "filed · basis " + str(a, "basis") + (a.get("pain_ref") == null ? "" : " · answers "
                            + str(a, "pain_ref")) + " · " + lng(a, "unregistered") + " capability(ies) not registered",
                    filed, null, null, proposer, c));

            Long decidedRound = null;
            var decidedAt = at(a, "decided_at");
            for (var r : jdbc.queryForList("""
                    select round, pain_ref, pain_version, experience_version,
                           cardinality(facets_covered) as covered, cardinality(facets_open) as open,
                           jsonb_array_length(gaps) as gaps, array_to_string(caused_by, ' ') as caused_by,
                           compared_by, compared_at
                      from design_alternative_comparison where alternative_id = ? order by round""", a.get("id"))) {
                var round = lng(r, "round");
                var causes = new ArrayList<String>();
                var pain = str(r, "pain_ref");
                if (pain != null) {
                    causes.add(ChainLink.pinned(pain, lng(r, "pain_version")));
                }
                causes.add(ChainLink.pinned(subject.experience(), lng(r, "experience_version")));
                causes.add(round > 1 ? ChainLink.pinned(ref, round - 1) : ref);
                // The round names its pain pinned above; every other reference it names, as written.
                ChainLink.refsIn(str(r, "caused_by")).stream().filter(x -> !x.equals(pain)).forEach(causes::add);
                var comparedAt = at(r, "compared_at");
                if (com.isc.edrak.alternative.DesignAlternatives.madeBy(comparedAt, decidedAt)) {
                    decidedRound = round;
                }
                out.add(new ChainLink(comparedAt, ChainLink.DESIGN_ALTERNATIVE, ref, round,
                        "round " + round + (pain == null ? "" : " against " + pain + " v" + lng(r, "pain_version"))
                                + " · " + lng(r, "covered") + " facet(s) covered, " + lng(r, "open") + " open · "
                                + lng(r, "gaps") + " gap(s)",
                        causes, null, null, "EDRAKQI".equals(actorOf(str(r, "compared_by"))) ? "EDRAKQI" : "PERSON",
                        c));
            }

            var state = str(a, "state");
            if (decidedAt != null && !"PROPOSED".equals(state)) {
                var causes = new ArrayList<String>();
                causes.add(decidedRound == null ? ref : ChainLink.pinned(ref, decidedRound));
                if (a.get("decision_ref") != null) {
                    causes.add(str(a, "decision_ref"));
                }
                if ("SET_ASIDE".equals(state)) {
                    // Set aside because another was chosen: the reason names it (refs only are read from it).
                    var m = DAL_REF.matcher(String.valueOf(a.get("decision_reason")));
                    while (m.find()) {
                        if (!m.group().equals(ref)) {
                            causes.add(m.group());
                        }
                    }
                }
                out.add(new ChainLink(decidedAt, ChainLink.DESIGN_ALTERNATIVE, ref, null,
                        state + (decidedRound == null ? "" : " on round " + decidedRound)
                                + (a.get("decision_ref") == null ? "" : " · recorded as " + str(a, "decision_ref")),
                        causes, null, null, "WITHDRAWN".equals(state) ? proposer : "PERSON", c));
            }
        }
        return out;
    }

    private void outcomeLinks(ChainSubject subject, List<ChainLink> out) {
        for (var r : jdbc.queryForList("""
                select public_id, outcome_public_id, pain_public_id, pain_version, state, proposed_by_type, proposed_at,
                       decided_at, array_to_string(caused_by, ' ') as caused_by
                  from outcome_pain_link where pain_public_id = any(?) order by proposed_at, public_id""",
                (Object) array(subject.pains()))) {
            var ref = str(r, "public_id");
            var causes = new ArrayList<String>();
            causes.add(str(r, "outcome_public_id"));
            causes.add(ChainLink.pinned(str(r, "pain_public_id"), lng(r, "pain_version")));
            causes.addAll(ChainLink.refsIn(str(r, "caused_by")));
            out.add(ChainLink.of(at(r, "proposed_at"), OUTCOME_PAIN_LINK, ref, null,
                    str(r, "outcome_public_id") + " relieves " + str(r, "pain_public_id") + " v" + lng(r, "pain_version")
                            + " · now " + str(r, "state"), causes, actor(str(r, "proposed_by_type"))));
            if (r.get("decided_at") != null) {
                out.add(ChainLink.of(at(r, "decided_at"), OUTCOME_PAIN_LINK_DECIDED, ref, null, str(r, "state"),
                        List.of(ref), "PERSON"));
            }
        }
    }

    @Override
    public boolean resolves(String cause) {
        if (cause == null) {
            return false;
        }
        var dal = DAL.matcher(cause);
        if (dal.matches()) {
            var n = dal.group(2) == null
                    ? jdbc.queryForObject("select count(*) from design_alternative where public_id = ?", Long.class,
                    dal.group(1))
                    : jdbc.queryForObject("select count(*) from design_alternative_comparison c join design_alternative a "
                    + "on a.id = c.alternative_id where a.public_id = ? and c.round = ?", Long.class, dal.group(1),
                    Integer.parseInt(dal.group(2)));
            return n != null && n > 0;
        }
        if (OPL.matcher(cause).matches()) {
            var n = jdbc.queryForObject("select count(*) from outcome_pain_link where public_id = ?", Long.class, cause);
            return n != null && n > 0;
        }
        return false;
    }

    private static String actor(String proposedByType) {
        return switch (proposedByType == null ? "" : proposedByType) {
            case "HUMAN" -> "PERSON";
            case "AGENT" -> "AGENT";
            default -> "EDRAKQI";
        };
    }

    /** Who compared: EdrakQi's engine, or someone else. */
    private static String actorOf(String comparedBy) {
        return comparedBy != null && comparedBy.toLowerCase(java.util.Locale.ROOT).startsWith("edrakqi") ? "EDRAKQI"
                : "PERSON";
    }
}
