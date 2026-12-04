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
 * The expert's answer in the chain (ADR-100 parts B and E; V158): why a pain was worded anew and why it was held.
 *
 * <ul>
 *   <li>a {@link ChainLink#PAIN_VERSION} link for each version {@code edrak.revise_pain} proposed, caused by the
 *       version it revises ({@code PAIN-…@n}), the move it answered — the agenda event on the session's log,
 *       {@code SES-…/e<sequence>} — the person's turn it was said in ({@code SES-…/t:<turnRef>}), the session and the
 *       references the agent named as its cause (SUG-, CHA-, PCT-…). It has the pain contributor's moment, session and
 *       (no) turn, so the chain merges the two into one link with their causes joined; this contributor is asked first,
 *       so the merged summary says REVISION or REFINEMENT;</li>
 *   <li>a {@link ChainLink#PAIN_REAFFIRMATION} link for each PRA-, caused by the version held, the move answered, the
 *       turn and the named causes, and the contest it was attached to as evidence;</li>
 *   <li>a {@link #MOVE_ANSWER} link for each answer {@code edrak.record_answer} linked to a move (ADR-103 part A,
 *       ANS-): caused by the pain version it is about, the move (its agenda event), the turn, the session, the
 *       suggestion and causes named, and — for an answer routed to a revision or reaffirmation — the version or PRA-
 *       it made. Its summary says the kind, the state (PROPOSED: awaiting a person) and the question's focus.</li>
 * </ul>
 * Never the expert's words: the summary is codes, versions and states.
 */
@Component
@Order(5)
public class PainAnswerChainContributor implements ManufacturingChainContributor {

    private static final Pattern PRA = Pattern.compile("^PRA-[0-9]{8}$");
    private static final Pattern ANS = Pattern.compile("^ANS-[0-9]{8}$");

    /** ADR-103 part A: an answer linked to the move it answers. */
    public static final String MOVE_ANSWER = "MOVE_ANSWER";

    private final JdbcTemplate jdbc;

    public PainAnswerChainContributor(JdbcTemplate jdbc) {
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
                select c.pain_public_id, c.version, c.kind, c.revises_version, c.session_public_id, c.turn_ref,
                       c.answering_event_sequence, c.caused_by::text as caused_by,
                       v.state, v.area_code, v.origin, v.origin_ref, v.classification, v.proposed_at
                  from pain_version_cause c join pain_version v on v.id = c.pain_version_id
                 where c.pain_public_id = any(?) order by c.pain_public_id, c.version""", (Object) pains)) {
            var ref = str(r, "pain_public_id");
            var version = lng(r, "version");
            var session = str(r, "session_public_id");
            var causes = new ArrayList<String>();
            causes.add(ChainLink.pinned(ref, lng(r, "revises_version")));
            causes.add(ChainLink.event(session, lng(r, "answering_event_sequence")));
            if (r.get("turn_ref") != null) {
                causes.add(ChainLink.turnOf(session, str(r, "turn_ref")));
            }
            causes.add(session);
            causes.addAll(ChainLink.refsIn(str(r, "caused_by")));
            // The pain contributor's identity for the same version: its moment, the session its origin names, no turn.
            var origin = str(r, "origin");
            var originSession = ChainLink.refsIn(str(r, "origin_ref")).stream().filter(x -> x.startsWith("SES-"))
                    .findFirst().orElse(null);
            out.add(new ChainLink(at(r, "proposed_at"), ChainLink.PAIN_VERSION, ref, version,
                    "v" + version + " " + str(r, "state") + " · area " + str(r, "area_code") + " · origin " + origin
                            + " · " + str(r, "kind") + " of v" + lng(r, "revises_version") + " · answering e"
                            + lng(r, "answering_event_sequence"),
                    causes, originSession, null, "AGENT_CONVERSATION".equals(origin) ? "AGENT" : "PERSON",
                    classification(r, "classification")));
        }
        for (var r : jdbc.queryForList("""
                select a.public_id, a.pain_public_id, a.pain_version, a.session_public_id, a.turn_ref,
                       a.answering_event_sequence, a.caused_by::text as caused_by,
                       jsonb_array_length(a.evidence_refs) as evidence, a.contest_public_id, a.attached_to_contest,
                       a.attribution_status, a.recorded_at, v.classification
                  from pain_reaffirmation a join pain_version v on v.id = a.pain_version_id
                 where a.pain_public_id = any(?) order by a.recorded_at, a.public_id""", (Object) pains)) {
            var ref = str(r, "pain_public_id");
            var session = str(r, "session_public_id");
            var causes = new ArrayList<String>();
            causes.add(ChainLink.pinned(ref, lng(r, "pain_version")));
            causes.add(ChainLink.event(session, lng(r, "answering_event_sequence")));
            if (r.get("turn_ref") != null) {
                causes.add(ChainLink.turnOf(session, str(r, "turn_ref")));
            }
            causes.add(session);
            causes.addAll(ChainLink.refsIn(str(r, "caused_by")));
            var contest = str(r, "contest_public_id");
            var attached = Boolean.TRUE.equals(r.get("attached_to_contest"));
            if (contest != null && attached) {
                causes.add(contest);
            }
            out.add(new ChainLink(at(r, "recorded_at"), ChainLink.PAIN_REAFFIRMATION, str(r, "public_id"), null,
                    "holds " + ref + " v" + lng(r, "pain_version") + " · answering e" + lng(r, "answering_event_sequence")
                            + " · " + lng(r, "evidence") + " evidence ref(s)"
                            + (contest == null ? "" : attached ? " · evidence for " + contest
                            : " · not attached to " + contest + " (" + str(r, "attribution_status") + ")"),
                    causes, session, str(r, "turn_ref"), "AGENT", classification(r, "classification")));
        }
        for (var r : jdbc.queryForList("""
                select a.public_id, a.pain_public_id, a.pain_version, a.kind, a.state, a.session_public_id,
                       a.turn_ref, a.answering_event_sequence, a.move_kind, a.suggestion_ref,
                       a.focus ->> 'focus' as focus, a.caused_by::text as caused_by, a.result_ref, a.recorded_at,
                       v.classification
                  from move_answer a
                  join pain_version v on v.pain_id = a.pain_id and v.version = a.pain_version
                 where a.pain_public_id = any(?) order by a.recorded_at, a.public_id""", (Object) pains)) {
            var ref = str(r, "pain_public_id");
            var session = str(r, "session_public_id");
            var causes = new ArrayList<String>();
            causes.add(ChainLink.pinned(ref, lng(r, "pain_version")));
            causes.add(ChainLink.event(session, lng(r, "answering_event_sequence")));
            if (r.get("turn_ref") != null) {
                causes.add(ChainLink.turnOf(session, str(r, "turn_ref")));
            }
            causes.add(session);
            causes.addAll(ChainLink.refsIn(str(r, "caused_by")));
            var result = str(r, "result_ref");
            var focus = str(r, "focus");
            out.add(new ChainLink(at(r, "recorded_at"), MOVE_ANSWER, str(r, "public_id"), null,
                    str(r, "kind") + " " + str(r, "state") + " · " + ref + " v" + lng(r, "pain_version")
                            + " · answering " + str(r, "move_kind") + " e" + lng(r, "answering_event_sequence")
                            + (focus == null ? "" : " · focus " + focus) + (result == null ? "" : " · made " + result),
                    causes, session, str(r, "turn_ref"), "AGENT", classification(r, "classification")));
        }
        return out;
    }

    @Override
    public boolean resolves(String cause) {
        if (cause != null && ANS.matcher(cause).matches()) {
            var n = jdbc.queryForObject("select count(*) from move_answer where public_id = ?", Long.class, cause);
            return n != null && n > 0;
        }
        if (cause == null || !PRA.matcher(cause).matches()) {
            return false;
        }
        var n = jdbc.queryForObject("select count(*) from pain_reaffirmation where public_id = ?", Long.class, cause);
        return n != null && n > 0;
    }
}
