package com.isc.edrak.chain;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Whether a cause the chain met is on the record (ADR-100 part D): a public id in its table, a version of it, an event
 * on a session's log, a turn of a session. What it does not know the prefix of is for the contributors to say.
 */
@Component
public class RecordRefs {

    /** The table and column each prefix is held in. */
    private static final Map<String, String> EXISTS = Map.ofEntries(
            Map.entry("PAIN", "select count(*) from pain where public_id = ?"),
            Map.entry("PREL", "select count(*) from pain_relationship where public_id = ?"),
            Map.entry("EXP", "select count(*) from experience where public_id = ?"),
            Map.entry("ENR", "select count(*) from enrichment_request where public_id = ?"),
            Map.entry("SUG", "select count(*) from helix_suggestion where public_id = ?"),
            Map.entry("PCT", "select count(*) from pain_contest where public_id = ?"),
            Map.entry("PCR", "select count(*) from pain_core_ruling where public_id = ?"),
            Map.entry("ASM", "select count(*) from assembly where public_id = ?"),
            Map.entry("GAP", "select count(*) from capability_gap where public_id = ?"),
            Map.entry("CGV", "select count(*) from constitutional_gate_verdict where public_id = ?"),
            Map.entry("BLP", "select count(*) from experience_blueprint where public_id = ?"),
            Map.entry("BLD", "select count(*) from build_request where public_id = ?"),
            Map.entry("SES", "select count(*) from agent_session where public_id = ?"),
            Map.entry("KN", "select count(*) from knowledge_entry where public_id = ?"),
            Map.entry("DEC", "select count(*) from decision_record where public_id = ?"),
            Map.entry("TXP", "select count(*) from transaction_pattern where public_id = ?"),
            // ADR-100 part E: what a design alternative rests on (a solution, a service, a capability) and what a
            // move names as its RECORD cause (an acquisition request asks the experience's open question).
            Map.entry("SOL", "select count(*) from solution where public_id = ?"),
            Map.entry("SVC", "select count(*) from business_service where public_id = ?"),
            Map.entry("CAP", "select count(*) from capability_reference where public_id = ?"),
            Map.entry("ACQ", "select count(*) from acquisition_request where public_id = ?"),
            Map.entry("PSN", "select count(*) from persona where public_id = ?"),
            Map.entry("OUT", "select count(*) from outcome_definition where public_id = ?"),
            Map.entry("PRN", "select count(*) from constitution_principle where public_id = ?"));

    /** A version of a record, for the prefixes whose versions are rows. */
    private static final Map<String, String> VERSION = Map.of(
            "PAIN", "select count(*) from pain p join pain_version v on v.pain_id = p.id where p.public_id = ? and v.version = ?",
            "EXP", "select count(*) from experience e join experience_version v on v.experience_id = e.id "
                    + "where e.public_id = ? and v.version = ?",
            "ASM", "select count(*) from assembly a join assembly_version v on v.assembly_id = a.id "
                    + "where a.public_id = ? and v.version = ?",
            "BLP", "select count(*) from experience_blueprint b join experience_blueprint_version v "
                    + "on v.blueprint_id = b.id where b.public_id = ? and v.version = ?",
            // ADR-102 A: a gate verdict is caused by each principle and vision statement it judged, at its version.
            "PRN", "select count(*) from constitution_principle p join constitution_version v "
                    + "on v.principle_id = p.id where p.public_id = ? and v.version = ?",
            // ADR-103 G (audit D-8): knowledge cited at a version resolves only when that version exists.
            "KN", "select count(*) from knowledge_entry k join knowledge_version v on v.knowledge_id = k.id "
                    + "where k.public_id = ? and v.version = ?");

    /**
     * ADR-103 G (audit D-8): the records that belong to one experience, and the query that says a ref is one of this
     * experience's (its id and public id, and its pains, are the arguments). A cause of such a kind that is another
     * experience's does not resolve in this chain. Records of other kinds (knowledge, decisions, principles, solutions,
     * capabilities, sessions…) are shared by many experiences and resolve wherever they are.
     */
    private static final Map<String, String> OWNED = Map.of(
            "CGV", "select count(*) from constitutional_gate_verdict where public_id = ? and experience_public_id = ?",
            "BLD", "select count(*) from build_request where public_id = ? and experience_public_id = ?",
            "BLP", "select count(*) from experience_blueprint where public_id = ? and experience_id = ?",
            "ASM", "select count(*) from assembly where public_id = ? and experience_id = ?",
            "GAP", "select count(*) from capability_gap where public_id = ? and experience_id = ?",
            "PCT", "select count(*) from pain_contest where public_id = ? and pain_public_id = any(?)",
            "PCR", "select count(*) from pain_core_ruling where public_id = ? and pain_public_id = any(?)");

    private static final Pattern REF = Pattern.compile("^([A-Z]{2,5})-[0-9]{8}$");
    private static final Pattern SESSION_PLACE = Pattern.compile("^(SES-[0-9]{8})/(e([0-9]+)|t:(.+))$");

    /** What a cause is, as far as the record goes; OUTSIDE: on the record, but another experience's (ADR-103 G). */
    public enum Found { YES, NO, UNKNOWN, OUTSIDE }

    private final JdbcTemplate jdbc;

    public RecordRefs(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * YES when the record holds it, NO when the record should and does not, UNKNOWN when its prefix is none the common
     * tables hold (a contributor's own: CHA-, PRA-, DAL-…). A {@code RULE:} is always YES: EdrakQi's rule is the cause.
     */
    public Found find(String cause) {
        if (cause == null || cause.isBlank()) {
            return Found.NO;
        }
        if (cause.startsWith("RULE:")) {
            return cause.length() > 5 ? Found.YES : Found.NO;
        }
        var place = SESSION_PLACE.matcher(cause);
        if (place.matches()) {
            var session = place.group(1);
            if (place.group(3) != null) {
                return count("select count(*) from agent_session_event e join agent_session s on s.id = e.session_id "
                        + "where s.public_id = ? and e.sequence = ?", session, Long.parseLong(place.group(3)));
            }
            return count("select count(*) from agent_session_turn t join agent_session s on s.id = t.session_id "
                    + "where s.public_id = ? and t.turn_ref = ?", session, place.group(4));
        }
        var at = cause.lastIndexOf('@');
        var ref = at > 0 ? cause.substring(0, at) : cause;
        Long version = null;
        if (at > 0) {
            try {
                version = Long.parseLong(cause.substring(at + 1));
            } catch (NumberFormatException notAVersion) {
                return Found.NO;
            }
        }
        var m = REF.matcher(ref);
        if (!m.matches()) {
            return Found.UNKNOWN;
        }
        var prefix = m.group(1);
        if (version != null && VERSION.containsKey(prefix)) {
            return count(VERSION.get(prefix), ref, version);
        }
        var sql = EXISTS.get(prefix);
        return sql == null ? Found.UNKNOWN : count(sql, ref);
    }

    /**
     * As {@link #find(String)}, within one experience's chain (ADR-103 G, audit D-8): a cause of a kind that belongs to
     * an experience resolves only when it is this one's — the experience itself, one of its pains (linked to it, heard
     * in it, or answered by one of its design alternatives), its Helix asks and suggestions, its gate verdicts,
     * blueprints, build requests, assemblies and gaps, and the contests and core rulings of its pains. Otherwise
     * {@link Found#OUTSIDE}.
     */
    public Found find(String cause, ChainSubject subject) {
        var found = find(cause);
        if (found != Found.YES || subject == null || cause.startsWith("RULE:") || SESSION_PLACE.matcher(cause).matches()) {
            return found;
        }
        var at = cause.lastIndexOf('@');
        var ref = at > 0 ? cause.substring(0, at) : cause;
        var m = REF.matcher(ref);
        if (!m.matches()) {
            return found;
        }
        var prefix = m.group(1);
        boolean own = switch (prefix) {
            case "EXP" -> ref.equals(subject.experience());
            case "PAIN" -> subject.pains().contains(ref) || pains(subject).contains(ref);
            case "ENR" -> subject.enrichments().contains(ref);
            case "SUG" -> subject.suggestions().contains(ref);
            case "CGV", "BLD" -> count(OWNED.get(prefix), ref, subject.experience()) == Found.YES;
            case "BLP", "ASM", "GAP" -> count(OWNED.get(prefix), ref, subject.experienceId()) == Found.YES;
            case "PCT", "PCR" -> count(OWNED.get(prefix), ref, (Object) pains(subject).toArray(String[]::new)) == Found.YES;
            default -> true;
        };
        return own ? Found.YES : Found.OUTSIDE;
    }

    /** The subject's pains, and the pains its design alternatives answer (as filed and as compared). */
    private java.util.Set<String> pains(ChainSubject subject) {
        var out = new java.util.TreeSet<>(subject.pains());
        if (subject.experienceId() != null) {
            out.addAll(jdbc.queryForList("select a.pain_ref from design_alternative a where a.experience_id = ? "
                    + "and a.pain_ref is not null union select c.pain_ref from design_alternative_comparison c "
                    + "join design_alternative a on a.id = c.alternative_id where a.experience_id = ? "
                    + "and c.pain_ref is not null", String.class, subject.experienceId(), subject.experienceId()));
        }
        return out;
    }

    private Found count(String sql, Object... args) {
        var n = jdbc.queryForObject(sql, Long.class, args);
        return n != null && n > 0 ? Found.YES : Found.NO;
    }
}
