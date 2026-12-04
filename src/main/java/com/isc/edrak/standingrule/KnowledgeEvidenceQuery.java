package com.isc.edrak.standingrule;

import com.isc.edrak.directed.OnRecordProposer;
import com.isc.edrak.mcp.McpToolService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * What stands behind one knowledge version, read from the record (owner, 18 October 2026: "for now it is coming
 * from the person or the agent representing the person").
 *
 * <ul>
 *   <li><b>A person's words.</b> Every quote it cites is bound to a person's statement in a sealed conversation
 *       (a fragment of locator STATEMENT in a CONVERSATION artifact), and at least one is. A quote still pending
 *       is a claim about what somebody said, not yet a fact about it.</li>
 *   <li><b>The agent representing a person.</b> It was proposed over {@code edrak.propose_knowledge} in a session
 *       acting for an identified HUMAN principal: Labeeb in that person's interview session, where the person
 *       is the one who asks for it to be recorded.</li>
 *   <li><b>Never an agent's guess or an outside agent's suggestion.</b> Origin EXTERNAL_AGENT (Helix), or a
 *       proposal tagged as inspired by a suggestion ({@code inspiredBy:}), is never the person's own word.</li>
 * </ul>
 *
 * <p>The people it rests on are the distinct {@code person_key}s of V104's {@code knowledge_citation_person}
 * (V097's rule), and the represented person's {@code human:} key. A document or a capability's answer it cites is
 * not a person; it counts as a confirmed source when confirmed knowledge already rests on the same artifact.
 */
@Component
public class KnowledgeEvidenceQuery implements KnowledgeEvidence {

    private record Version(String origin, List<String> concepts, String ref, long version) {
    }

    private final JdbcTemplate jdbc;

    public KnowledgeEvidenceQuery(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Evidence of(UUID knowledgeVersionId) {
        var row = jdbc.query("""
                SELECT kv.origin, kv.concept_codes, e.public_id, kv.version
                FROM knowledge_version kv JOIN knowledge_entry e ON e.id = kv.knowledge_id WHERE kv.id = ?""",
                (rs, n) -> new Version(rs.getString(1), concepts(rs.getArray(2)), rs.getString(3), rs.getLong(4)),
                knowledgeVersionId).stream().findFirst().orElse(null);
        if (row == null) {
            return new Evidence(false, false, Set.of(), 0, false);
        }
        var external = "EXTERNAL_AGENT".equals(row.origin())
                || row.concepts().stream().anyMatch(c -> c.startsWith(OnRecordProposer.INSPIRED_BY));

        // The quotes it cites: pending, bound to a person's sealed statement, or bound to a source that is not a person.
        var counts = jdbc.queryForMap("""
                SELECT count(*) FILTER (WHERE r.source_fragment_id IS NULL) AS pending,
                       count(*) FILTER (WHERE a.kind = 'CONVERSATION' AND f.locator_type = 'STATEMENT') AS statements
                FROM object_source_ref r
                LEFT JOIN source_fragment f ON f.id = r.source_fragment_id
                LEFT JOIN source_artifact a ON a.id = f.source_artifact_id
                WHERE r.object_type = 'KNOWLEDGE_VERSION' AND r.object_id = ?""", knowledgeVersionId);
        var pending = ((Number) counts.get("pending")).longValue();
        var statements = ((Number) counts.get("statements")).longValue();
        // Sealed statements it cites by fragment id count as the person's words too.
        var byId = jdbc.queryForObject("""
                SELECT count(*) FROM knowledge_version_source_ref k
                JOIN source_fragment f ON f.id = k.source_fragment_id
                JOIN source_artifact a ON a.id = f.source_artifact_id
                WHERE k.knowledge_version_id = ? AND a.kind = 'CONVERSATION' AND f.locator_type = 'STATEMENT'""",
                Long.class, knowledgeVersionId);
        var fromPerson = pending == 0 && statements + (byId == null ? 0 : byId) > 0;

        var people = new LinkedHashSet<>(jdbc.queryForList("SELECT person_key FROM knowledge_citation_person "
                + "WHERE knowledge_version_id = ? ORDER BY person_key", String.class, knowledgeVersionId));
        var represented = representedPerson(row.ref(), row.version());
        represented.ifPresent(p -> people.add("human:" + p));

        return new Evidence(fromPerson || represented.isPresent(), external, people,
                confirmedSourceMatches(knowledgeVersionId), pending == 0);
    }

    /** The HUMAN principal the session it was proposed in acts for, when it was proposed in one. */
    java.util.Optional<String> representedPerson(String knowledgeRef, long version) {
        return jdbc.queryForList("""
                SELECT btrim(s.acting_for_id) FROM tool_invocation t
                JOIN agent_session s ON s.public_id = t.session_public_id
                WHERE t.tool_name = ? AND t.result_public_id = ? AND t.result_version = ?
                  AND s.acting_for_type = 'HUMAN' AND coalesce(btrim(s.acting_for_id), '') <> ''
                ORDER BY t.invoked_at LIMIT 1""", String.class, McpToolService.TOOL_PROPOSE_KNOWLEDGE, knowledgeRef,
                version).stream().findFirst();
    }

    /**
     * Documents and capability answers it cites (by fragment id, or by a quote bound to one) that confirmed
     * knowledge already rests on: the confirmed sources it matches.
     */
    private int confirmedSourceMatches(UUID knowledgeVersionId) {
        var n = jdbc.queryForObject("""
                WITH cited AS (
                    SELECT f.source_artifact_id AS artifact, k.knowledge_version_id AS version
                    FROM knowledge_version_source_ref k JOIN source_fragment f ON f.id = k.source_fragment_id
                    UNION
                    SELECT f.source_artifact_id, r.object_id
                    FROM object_source_ref r JOIN source_fragment f ON f.id = r.source_fragment_id
                    WHERE r.object_type = 'KNOWLEDGE_VERSION')
                SELECT count(DISTINCT mine.artifact) FROM cited mine
                JOIN source_artifact a ON a.id = mine.artifact AND a.kind IN ('DOCUMENT', 'CAPABILITY')
                WHERE mine.version = ?
                  AND EXISTS (SELECT 1 FROM cited other JOIN knowledge_version kv ON kv.id = other.version
                              WHERE other.artifact = mine.artifact AND kv.state = 'CONFIRMED' AND kv.id <> ?)""",
                Long.class, knowledgeVersionId, knowledgeVersionId);
        return n == null ? 0 : n.intValue();
    }

    private static List<String> concepts(java.sql.Array array) {
        try {
            return array == null ? List.of() : Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
        } catch (java.sql.SQLException unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }
}
