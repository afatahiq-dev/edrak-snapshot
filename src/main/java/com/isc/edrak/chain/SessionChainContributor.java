package com.isc.edrak.chain;

import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static com.isc.edrak.chain.Rows.array;
import static com.isc.edrak.chain.Rows.at;
import static com.isc.edrak.chain.Rows.lng;
import static com.isc.edrak.chain.Rows.str;

/**
 * The conversations in the chain (ADR-100 part D): each session the record ties to the experience, counted (its turns
 * by who spoke, its events), never quoted; each move EdrakQi put on an agenda there that names the experience, one of
 * its pains or one of its Helix asks or suggestions, with what caused it (audit backlog item 6: the move's
 * {@code causedBy}); each such move's retirement (V152) and why; and the turns and events those causes name, by
 * reference and sequence.
 *
 * <p>Like the agenda trace (a person's read, never an agent's), a move is shown only where it was new: a move carried
 * from the agenda before is the same link. A move recorded before moves carried their causes has none, and the chain's
 * check says so.
 */
@Component
@Order(30)
public class SessionChainContributor implements ManufacturingChainContributor {

    /** A retirement's outcome naming the pain version the expert's revision made (MoveRetirement: {@code PAIN-…/v2}). */
    private static final java.util.regex.Pattern PAIN_VERSION_OUTCOME =
            java.util.regex.Pattern.compile("^(PAIN-[0-9]{8})/v([0-9]+)$");

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public SessionChainContributor(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<ChainLink> links(ChainSubject subject) {
        var out = new ArrayList<ChainLink>();
        if (subject.sessions().isEmpty()) {
            return out;
        }
        var sessions = array(subject.sessions());
        var relevant = subject.relevant();
        for (var r : jdbc.queryForList("""
                select s.public_id, s.agent_class, s.channel, s.state, s.opened_at,
                       (select count(*) from agent_session_turn t where t.session_id = s.id) as turns,
                       (select count(*) from agent_session_turn t where t.session_id = s.id and t.role = 'HUMAN') as human,
                       (select count(*) from agent_session_event e where e.session_id = s.id) as events,
                       (select count(*) from agent_session_event e where e.session_id = s.id
                           and e.event_type = 'EDRAKQI_TURN') as agendas
                  from agent_session s where s.public_id = any(?) order by s.public_id""", (Object) sessions)) {
            var turns = lng(r, "turns");
            var human = lng(r, "human");
            out.add(new ChainLink(at(r, "opened_at"), ChainLink.SESSION, str(r, "public_id"), null,
                    str(r, "agent_class") + " · " + str(r, "channel") + " · " + str(r, "state") + " · " + turns
                            + " turn(s) (" + human + " person, " + (turns - human) + " agent) · " + lng(r, "events")
                            + " event(s), " + lng(r, "agendas") + " agenda(s)",
                    List.of(), str(r, "public_id"), null, "AGENT", null));
        }

        // The moves on the agendas that touch the chain, where they were new.
        var cited = new TreeMap<String, Set<String>>(); // session → cited places (e<seq> / t:<turn>)
        String session = null;
        Set<String> before = Set.of();
        for (var r : jdbc.queryForList("""
                select s.public_id, e.sequence, e.created_at, e.payload -> 'moves' as moves
                  from agent_session_event e join agent_session s on s.id = e.session_id
                 where s.public_id = any(?) and e.event_type = 'EDRAKQI_TURN'
                 order by s.public_id, e.sequence""", (Object) sessions)) {
            var ses = str(r, "public_id");
            if (!ses.equals(session)) {
                session = ses;
                before = Set.of();
            }
            List<Map<String, Object>> moves = r.get("moves") == null ? List.of()
                    : json.readValue(String.valueOf(r.get("moves")), List.class);
            var sequence = lng(r, "sequence");
            var identities = new HashSet<String>();
            for (var i = 0; i < moves.size(); i++) {
                var m = moves.get(i);
                var refs = strings(m.get("refs"));
                var identity = m.get("kind") + "|" + String.join(",", refs) + "|" + (m.get("mark") == null ? "" : m.get("mark"));
                identities.add(identity);
                var causes = m.get("causedBy") instanceof List<?> l ? (List<Object>) l : null;
                var causeRefs = new ArrayList<String>();
                var carried = false;
                if (causes != null) {
                    for (var c : causes) {
                        if (!(c instanceof Map<?, ?> cm)) {
                            continue;
                        }
                        var kind = String.valueOf(cm.get("kind"));
                        var ref = cm.get("ref") == null ? null : String.valueOf(cm.get("ref"));
                        var seq = cm.get("sequence") instanceof Number n ? n.longValue() : null;
                        switch (kind) {
                            case "CARRIED" -> carried = true;
                            case "RULE" -> causeRefs.add(ChainLink.rule(ref == null ? "UNNAMED" : ref));
                            case "EVENT" -> {
                                if (seq != null) {
                                    causeRefs.add(ChainLink.event(ses, seq));
                                    cited.computeIfAbsent(ses, k -> new TreeSet<>()).add("e" + seq);
                                } else if (ref != null) {
                                    causeRefs.add(ChainLink.turnOf(ses, ref));
                                    cited.computeIfAbsent(ses, k -> new TreeSet<>()).add("t:" + ref);
                                }
                            }
                            default -> {
                                if (ref != null) {
                                    causeRefs.add(ref);
                                }
                            }
                        }
                    }
                }
                var isNew = causes != null ? !carried : !before.contains(identity);
                if (!isNew) {
                    continue;
                }
                var touches = refs.stream().anyMatch(relevant::contains) || causeRefs.stream().anyMatch(relevant::contains);
                if (!touches) {
                    continue;
                }
                var shown = refs.size() > 4 ? String.join(", ", refs.subList(0, 4)) + " …" : String.join(", ", refs);
                out.add(new ChainLink(at(r, "created_at"), ChainLink.MOVE, ChainLink.event(ses, sequence) + "#" + (i + 1),
                        null, m.get("kind") + (shown.isEmpty() ? "" : " on " + shown)
                        + (causes == null ? " · causes not recorded" : ""),
                        causeRefs, ses, null, "EDRAKQI", null));
            }
            before = identities;
        }

        // The moves that retired from a conversation, and why (V152).
        var relevantArray = array(relevant);
        for (var r : jdbc.queryForList("""
                select session_public_id, move_key, kind, reason, shows, outcome_ref, agenda_version, retired_at
                  from move_retirement
                 where session_public_id = any(?) and (jsonb_exists_any(refs, ?) or outcome_ref = any(?))
                 order by retired_at, move_key""", sessions, relevantArray, relevantArray)) {
            var ses = str(r, "session_public_id");
            var causes = new ArrayList<String>();
            causes.add(ChainLink.event(ses, lng(r, "agenda_version")));
            cited.computeIfAbsent(ses, k -> new TreeSet<>()).add("e" + lng(r, "agenda_version"));
            var outcome = str(r, "outcome_ref");
            var reason = str(r, "reason");
            var version = outcome == null ? null : PAIN_VERSION_OUTCOME.matcher(outcome);
            if (version != null && version.matches()) {
                // ADR-100 parts A+B: an INVESTIGATE retired by the expert's revision names the version it made.
                causes.add(ChainLink.pinned(version.group(1), Long.parseLong(version.group(2))));
            } else if (outcome != null) {
                if (ChainLink.PUBLIC_ID.matcher(outcome).matches()) {
                    causes.add(outcome);
                } else {
                    causes.add(ChainLink.turnOf(ses, outcome));
                    cited.computeIfAbsent(ses, k -> new TreeSet<>()).add("t:" + outcome);
                }
            } else {
                causes.add(ChainLink.rule(reason));
            }
            out.add(new ChainLink(at(r, "retired_at"), ChainLink.MOVE_RETIRED, ses + "/r:" + str(r, "move_key"), null,
                    str(r, "kind") + " retired · " + reason + " · shown " + lng(r, "shows") + " time(s)", causes, ses,
                    null, "EDRAKQI", null));
        }

        // The places in a conversation the causes above name: by sequence and turn ref, never their words.
        for (var e : cited.entrySet()) {
            var ses = e.getKey();
            var sequences = e.getValue().stream().filter(x -> x.startsWith("e")).map(x -> Long.parseLong(x.substring(1)))
                    .toArray(Long[]::new);
            var turns = e.getValue().stream().filter(x -> x.startsWith("t:")).map(x -> x.substring(2)).toArray(String[]::new);
            if (sequences.length > 0) {
                for (var r : jdbc.queryForList("""
                        select e.sequence, e.event_type, e.created_at from agent_session_event e
                          join agent_session s on s.id = e.session_id
                         where s.public_id = ? and e.sequence = any(?) order by e.sequence""", ses, sequences)) {
                    out.add(new ChainLink(at(r, "created_at"), ChainLink.SESSION_EVENT,
                            ChainLink.event(ses, lng(r, "sequence")), null, str(r, "event_type") + " #" + lng(r, "sequence"),
                            List.of(ses), ses, null, "EDRAKQI_TURN".equals(str(r, "event_type")) ? "EDRAKQI" : "AGENT",
                            null));
                }
            }
            if (turns.length > 0) {
                for (var r : jdbc.queryForList("""
                        select t.turn_ref, t.sequence, t.role, t.spoken_at from agent_session_turn t
                          join agent_session s on s.id = t.session_id
                         where s.public_id = ? and t.turn_ref = any(?) order by t.sequence""", ses, turns)) {
                    var human = "HUMAN".equals(str(r, "role"));
                    out.add(new ChainLink(at(r, "spoken_at"), ChainLink.TURN, ChainLink.turnOf(ses, str(r, "turn_ref")),
                            null, (human ? "person" : "agent") + " turn #" + lng(r, "sequence"), List.of(ses), ses,
                            str(r, "turn_ref"), human ? "PERSON" : "AGENT", null));
                }
            }
        }
        return out;
    }

    private static List<String> strings(Object value) {
        if (!(value instanceof List<?> l)) {
            return List.of();
        }
        var out = new LinkedHashSet<String>();
        l.forEach(x -> {
            if (x != null) {
                out.add(String.valueOf(x));
            }
        });
        return List.copyOf(out);
    }
}
