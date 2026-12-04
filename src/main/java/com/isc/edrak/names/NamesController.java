package com.isc.edrak.names;

import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Names for identifiers, so the conversation reads as human language: the
 * person sees "the experience <em>Owners list idle equipment</em>", never
 * EXP-00000001. The identifier stays on the record and for engineers; this
 * only says what each one is called. Titles come back only for what the
 * caller may read (proposals included for those who may read them); an
 * unknown or unreadable id comes back as its kind alone.
 *
 * <p>What the caller may read is decided by each record's own classification,
 * never by one assumed for it. The identifiers are sequential and anybody can
 * ask for two hundred at a time, so a kind gated on a guessed classification
 * is a list of names for anyone who counts. Where a record has no
 * classification of its own, the one it inherits is worked out from what it
 * is made of; where nothing can be worked out, it is not named.
 *
 * <p>Served at {@code /api/v1/names}: naming an identifier is the core's
 * knowledge, not the console's, and any console may ask. The console's route
 * stays as an alias on the same handler, under the same rule. It is still
 * switched on with the console, as it was: a console hosted elsewhere is a
 * console all the same, and this change widens no surface.
 */
@RestController
@RequestMapping({"/api/v1/names", "/api/v1/console/names"})
@ConditionalOnProperty(prefix = "edrak.console", name = "enabled", havingValue = "true")
public class NamesController {

    public static final Pattern ID = Pattern.compile("\\b(KN|EXP|DEC|ASM|BLD|DOM|PRN|REL|SES|LRN|EPI|PAT|PSN|OUT|CAP|SRC|PRP|CRT|AUT|CMP|ING|COMP|TXP|SVC|SOL|NEG)-\\d{3,}\\b");

    /** One resolved identifier: what kind of thing it is, what it is called, and its state. */
    public record Name(String id, String kind, String title, String state) {
    }

    private final JdbcTemplate jdbc;
    private final CallerIdentityResolver callerResolver;

    public NamesController(JdbcTemplate jdbc, CallerIdentityResolver callerResolver) {
        this.jdbc = jdbc;
        this.callerResolver = callerResolver;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public Map<String, Name> names(@RequestParam("ids") String ids) {
        var caller = callerResolver.current();
        var out = new LinkedHashMap<String, Name>();
        var wanted = new LinkedHashSet<String>();
        for (var raw : ids.split("[,\\s]+")) {
            var id = raw.strip().toUpperCase();
            if (ID.matcher(id).matches()) wanted.add(id);
            if (wanted.size() >= 200) break;
        }
        for (var id : wanted) {
            out.put(id, resolve(id, caller));
        }
        return out;
    }

    private Name resolve(String id, CallerIdentity caller) {
        var prefix = id.substring(0, id.indexOf('-'));
        var proposals = caller.mayReadProposals();
        // A rejected thing still has a name; whoever may read proposals may read what was rejected.
        var states = proposals ? "('CONFIRMED','PROPOSED','SUPERSEDED','REJECTED')" : "('CONFIRMED','SUPERSEDED')";
        // The experience a title borrows its name from is a record of its own,
        // with its own state and classification. It is chosen from what this
        // caller may see, and its classification gates the name it lends.
        var experienceName = "LEFT JOIN LATERAL (SELECT x.name, x.classification FROM experience_version x WHERE x.experience_id = %s AND x.state IN " + states
                + " ORDER BY x.version DESC LIMIT 1) n ON true ";
        try {
            return switch (prefix) {
                case "KN" -> one(id, "knowledge", "SELECT v.title, v.state, v.classification FROM knowledge_version v JOIN knowledge_entry e ON e.id = v.knowledge_id "
                        + "WHERE e.public_id = ? AND v.state IN " + states + " ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, v.version DESC LIMIT 1", caller);
                case "EXP" -> one(id, "experience", "SELECT v.name AS title, v.state, v.classification FROM experience_version v JOIN experience e ON e.id = v.experience_id "
                        + "WHERE e.public_id = ? AND v.state IN " + states + " ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 WHEN 'SUPERSEDED' THEN 2 ELSE 3 END, v.version DESC LIMIT 1", caller);
                case "DEC" -> one(id, "decision", "SELECT title, state::text AS state, classification::text AS classification FROM decision_record WHERE public_id = ? AND state IN " + states, caller);
                case "ASM" -> one(id, "assembly", "SELECT 'how ' || coalesce(n.name, v.intent) || ' is put together' AS title, v.state, v.classification, n.classification AS name_classification "
                        + "FROM assembly_version v JOIN assembly a ON a.id = v.assembly_id " + experienceName.formatted("a.experience_id")
                        + "WHERE a.public_id = ? AND v.state IN " + states
                        + " ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, v.version DESC LIMIT 1", caller);
                // A build request carries no classification of its own: it is a
                // package of one experience version and perhaps one assembly
                // version, and it is as sensitive as the more sensitive of the two.
                // An assembly it names that cannot be found is not assumed harmless.
                case "BLD" -> one(id, "build request", "SELECT 'the build of ' || coalesce(x.name, b.experience_public_id) AS title, b.state, x.classification, "
                        + "CASE WHEN b.assembly_public_id IS NULL THEN NULL ELSE coalesce(av.classification, 'UNRESOLVED') END AS assembly_classification "
                        + "FROM build_request b LEFT JOIN experience e ON e.public_id = b.experience_public_id "
                        + "LEFT JOIN experience_version x ON x.experience_id = e.id AND x.version = b.experience_version "
                        + "LEFT JOIN assembly a ON a.public_id = b.assembly_public_id "
                        + "LEFT JOIN assembly_version av ON av.assembly_id = a.id AND av.version = b.assembly_version WHERE b.public_id = ?", caller);
                case "DOM" -> one(id, "area", "SELECT v.name AS title, v.state, v.classification FROM knowledge_domain_version v JOIN knowledge_domain d ON d.id = v.domain_id "
                        + "WHERE d.public_id = ? AND v.state IN " + states + " ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, v.version DESC LIMIT 1", caller);
                case "PRN" -> one(id, "principle", "SELECT v.title, v.state, v.classification FROM constitution_version v JOIN constitution_principle p ON p.id = v.principle_id "
                        + "WHERE p.public_id = ? AND v.state IN " + states + " ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, v.version DESC LIMIT 1", caller);
                case "PAT" -> one(id, "pattern", "SELECT v.name AS title, v.state, v.classification FROM experience_pattern_version v JOIN experience_pattern p ON p.id = v.pattern_id "
                        + "WHERE p.public_id = ? AND v.state IN " + states + " ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, v.version DESC LIMIT 1", caller);
                case "LRN" -> one(id, "learning", "SELECT v.statement AS title, v.state, v.classification FROM learning_version v JOIN learning l ON l.id = v.learning_id "
                        + "WHERE l.public_id = ? AND v.state IN " + states + " ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, v.version DESC LIMIT 1", caller);
                case "PSN" -> one(id, "persona", "SELECT v.name AS title, v.state, v.classification FROM persona_version v JOIN persona p ON p.id = v.persona_id "
                        + "WHERE p.public_id = ? AND v.state IN " + states + " ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, v.version DESC LIMIT 1", caller);
                case "OUT" -> one(id, "metric", "SELECT v.name AS title, v.state, v.classification FROM outcome_definition_version v JOIN outcome_definition o ON o.id = v.outcome_id "
                        + "WHERE o.public_id = ? AND v.state IN " + states + " ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, v.version DESC LIMIT 1", caller);
                // ADR-059 (D-2): a component of an area, named by its wording.
                case "COMP" -> one(id, "component", "SELECT v.name AS title, v.state, v.classification FROM component_version v JOIN component c ON c.id = v.component_id "
                        + "WHERE c.public_id = ? AND v.state IN " + states + " ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, v.version DESC LIMIT 1", caller);
                // ADR-070: a transaction pattern and a service, named by their wording.
                case "TXP" -> one(id, "transaction pattern", "SELECT v.name AS title, v.state, v.classification FROM transaction_pattern_version v JOIN transaction_pattern p ON p.id = v.pattern_id "
                        + "WHERE p.public_id = ? AND v.state IN " + states + " ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, v.version DESC LIMIT 1", caller);
                case "SVC" -> one(id, "service", "SELECT v.name AS title, v.state, v.classification FROM business_service_version v JOIN business_service s ON s.id = v.service_id "
                        + "WHERE s.public_id = ? AND v.state IN " + states + " ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, v.version DESC LIMIT 1", caller);
                // ADR-071: a solution proposed against a pain, named by its title.
                case "SOL" -> one(id, "solution", "SELECT v.title AS title, v.state, v.classification FROM solution_version v JOIN solution s ON s.id = v.solution_id "
                        + "WHERE s.public_id = ? AND v.state IN " + states + " ORDER BY CASE v.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, v.version DESC LIMIT 1", caller);
                // ADR-074: a negotiation, named by the title of the draft on its current round.
                // A process record, read by whoever may read proposals or is a party to it;
                // the draft is about its pain (and the experience it names), so their
                // classifications gate the name.
                case "NEG" -> proposals || isParty(id, caller) ? one(id, "negotiation", "SELECT r.draft ->> 'title' AS title, g.state, pv.classification, "
                        + "n.classification AS name_classification FROM negotiation g "
                        + "JOIN negotiation_round r ON r.negotiation_id = g.id AND r.round = g.current_round JOIN pain p ON p.public_id = g.pain_ref "
                        + "LEFT JOIN LATERAL (SELECT x.classification FROM pain_version x WHERE x.pain_id = p.id AND x.state IN " + states
                        + " ORDER BY CASE x.state WHEN 'CONFIRMED' THEN 0 WHEN 'PROPOSED' THEN 1 ELSE 2 END, x.version DESC LIMIT 1) pv ON true "
                        + "LEFT JOIN experience e ON e.public_id = g.experience_ref " + experienceName.formatted("e.id")
                        + "WHERE g.public_id = ?", caller) : new Name(id, "negotiation", null, null);
                case "CAP" -> one(id, "capability", "SELECT name AS title, 'REGISTERED' AS state, classification::text AS classification FROM capability_reference WHERE public_id = ?", caller);
                case "REL" -> relationship(id, caller, proposals, states);
                case "SES" -> session(id, caller);
                case "EPI" -> one(id, "run", "SELECT 'a run of ' || coalesce(n.name, 'an experience') AS title, ep.status::text AS state, ep.classification, n.classification AS name_classification "
                        + "FROM episode ep " + experienceName.formatted("ep.experience_id") + "WHERE ep.public_id = ?", caller);
                default -> new Name(id, kindOf(prefix), null, null);
            };
        } catch (RuntimeException unreadable) {
            return new Name(id, kindOf(prefix), null, null);
        }
    }

    /**
     * One row, named only if the caller may read every classification on it:
     * the record's own, in {@code classification}, and that of anything it
     * borrows words from, in a column ending {@code _classification}. A
     * borrowed column left null means nothing was borrowed. The record's own
     * left null, or holding a value nobody can be cleared for, names nothing:
     * a classification that cannot be read is not taken to be a harmless one.
     */
    private Name one(String id, String kind, String sql, CallerIdentity caller) {
        var rows = jdbc.queryForList(sql, id);
        if (rows.isEmpty()) {
            return new Name(id, kind, null, null);
        }
        var row = rows.get(0);
        if (!readable(row.get("classification"), caller)) {
            return new Name(id, kind, null, null);
        }
        for (var column : row.entrySet()) {
            if (column.getKey().endsWith("_classification") && column.getValue() != null && !readable(column.getValue(), caller)) {
                return new Name(id, kind, null, null);
            }
        }
        return new Name(id, kind, row.get("title") == null ? null : String.valueOf(row.get("title")), row.get("state") == null ? null : String.valueOf(row.get("state")));
    }

    private static boolean readable(Object classification, CallerIdentity caller) {
        if (classification == null) {
            return false;
        }
        try {
            return caller.mayRead(Classification.valueOf(String.valueOf(classification)));
        } catch (IllegalArgumentException unknownClassification) {
            return false;
        }
    }

    /**
     * A relationship has no classification column because it has no content
     * of its own: it is a claim about two objects. Naming it tells the caller
     * that both ends exist and are joined, so it is named only to a caller who
     * may read both ends, and the more restrictive end decides. An end is
     * judged by every version of it this caller could see; an end with none,
     * or of a kind this cannot judge, names nothing. A proposed or rejected
     * edge is a proposal like any other.
     */
    private Name relationship(String id, CallerIdentity caller, boolean proposals, String states) {
        var rows = jdbc.queryForList("SELECT lower(replace(relationship_type::text, '_', ' ')) AS title, state::text AS state, "
                + "source_object_type, source_object_id, target_object_type, target_object_id FROM knowledge_relationship WHERE public_id = ?", id);
        if (rows.isEmpty()) {
            return new Name(id, "relationship", null, null);
        }
        var row = rows.get(0);
        var state = String.valueOf(row.get("state"));
        if (!proposals && !("CONFIRMED".equals(state) || "ARCHIVED".equals(state))) {
            return new Name(id, "relationship", null, null);
        }
        if (!mayReadEnd(String.valueOf(row.get("source_object_type")), row.get("source_object_id"), caller, states)
                || !mayReadEnd(String.valueOf(row.get("target_object_type")), row.get("target_object_id"), caller, states)) {
            return new Name(id, "relationship", null, null);
        }
        return new Name(id, "relationship", String.valueOf(row.get("title")), state);
    }

    private boolean mayReadEnd(String type, Object endId, CallerIdentity caller, String states) {
        var sql = switch (type) {
            case "KNOWLEDGE", "POLICY" -> "SELECT classification FROM knowledge_version WHERE knowledge_id = ? AND state IN " + states;
            case "EXPERIENCE" -> "SELECT classification FROM experience_version WHERE experience_id = ? AND state IN " + states;
            case "EXPERIENCE_PATTERN" -> "SELECT classification FROM experience_pattern_version WHERE pattern_id = ? AND state IN " + states;
            case "PERSONA" -> "SELECT classification FROM persona_version WHERE persona_id = ? AND state IN " + states;
            case "CONSTITUTION_PRINCIPLE" -> "SELECT classification FROM constitution_version WHERE principle_id = ? AND state IN " + states;
            case "LEARNING" -> "SELECT classification FROM learning_version WHERE learning_id = ? AND state IN " + states;
            case "OUTCOME" -> "SELECT classification FROM outcome_definition_version WHERE outcome_id = ? AND state IN " + states;
            case "DOMAIN" -> "SELECT classification FROM knowledge_domain_version WHERE domain_id = ? AND state IN " + states;
            case "DECISION" -> "SELECT classification::text FROM decision_record WHERE id = ? AND state IN " + states;
            case "EPISODE" -> "SELECT classification FROM episode WHERE id = ?";
            case "CAPABILITY" -> "SELECT classification FROM capability_reference WHERE id = ?";
            default -> null;
        };
        if (sql == null) {
            return false;
        }
        var classifications = jdbc.queryForList(sql, String.class, endId);
        return !classifications.isEmpty() && classifications.stream().allMatch(c -> readable(c, caller));
    }

    /** Whether the calling agent is one of the parties a negotiation is put to. */
    private boolean isParty(String id, CallerIdentity caller) {
        if (!caller.isAgent() || caller.agentId() == null) {
            return false;
        }
        var n = jdbc.queryForObject("SELECT count(*) FROM negotiation WHERE public_id = ? AND EXISTS (SELECT 1 FROM "
                + "jsonb_array_elements(parties) q WHERE lower(q ->> 'agentId') = lower(?))", Long.class, id, caller.agentId());
        return n != null && n > 0;
    }

    /**
     * A conversation has no classification; it has an owner (ADR-049). Its
     * name says which agent holds it, so it is given only to those who stand
     * in it without anyone having to write that down: the agent that holds
     * it, another agent acting for the same principal, or a validator acting
     * for that principal. A validator outside it reads it across principals,
     * which is an audited act on the session itself; naming it here would be
     * the same sight without the record, so this does not.
     */
    private Name session(String id, CallerIdentity caller) {
        var rows = jdbc.queryForList("SELECT 'the relationship session of ' || agent_id AS title, agent_id, owning_principal, state::text AS state "
                + "FROM agent_session WHERE public_id = ?", id);
        if (rows.isEmpty()) {
            return new Name(id, "relationship session", null, null);
        }
        var row = rows.get(0);
        var holds = caller.isAgent() && caller.agentId() != null && caller.agentId().equals(row.get("agent_id"));
        var principal = row.get("owning_principal") == null ? null : String.valueOf(row.get("owning_principal"));
        var standsIn = principal != null && (caller.isAgent() || caller.hasScope(CallerIdentity.SCOPE_VALIDATE))
                && principalsOf().contains(principal);
        if (!holds && !standsIn) {
            return new Name(id, "relationship session", null, null);
        }
        return new Name(id, "relationship session", String.valueOf(row.get("title")), String.valueOf(row.get("state")));
    }

    /** Whom the caller may represent, as the identity provider issued it; empty when it says nothing. */
    private List<String> principalsOf() {
        try {
            var claims = callerResolver.currentAgentClaims();
            return claims == null ? List.of() : claims.principals();
        } catch (RuntimeException noClaims) {
            return List.of();
        }
    }

    static String kindOf(String prefix) {
        return switch (prefix) {
            case "KN" -> "knowledge"; case "EXP" -> "experience"; case "DEC" -> "decision"; case "ASM" -> "assembly"; case "BLD" -> "build request";
            case "DOM" -> "area"; case "PRN" -> "principle"; case "REL" -> "relationship"; case "SES" -> "relationship session"; case "LRN" -> "learning";
            case "EPI" -> "run"; case "PAT" -> "pattern"; case "PSN" -> "persona"; case "OUT" -> "metric"; case "CAP" -> "capability"; case "SRC" -> "source";
            case "PRP" -> "proposal"; case "CRT" -> "critique"; case "AUT" -> "authority"; case "CMP" -> "compatibility"; case "CPS" -> "composition"; case "KRQ" -> "kernel request"; case "ING" -> "ingestion";
            case "COMP" -> "component";
            case "TXP" -> "transaction pattern"; case "SVC" -> "service"; case "SOL" -> "solution";
            case "NEG" -> "negotiation";
            default -> "record";
        };
    }

    static List<String> idsIn(String text) {
        var out = new LinkedHashSet<String>();
        var m = ID.matcher(text == null ? "" : text);
        while (m.find()) out.add(m.group());
        return List.copyOf(out);
    }
}
