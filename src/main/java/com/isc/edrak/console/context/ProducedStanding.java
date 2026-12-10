package com.isc.edrak.console.context;

import com.isc.edrak.console.ConsoleChatSession;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * How what a conversation produced stands now, read from the record on every turn.
 *
 * <p>The chat remembered each thing it put on the record with the state the tool answered at that moment, and
 * nothing ever read it again. On 10 December 2026 (chat-a25e847b25-1) it proposed two audiences at 06:07, the
 * owner confirmed both on the Personas page at 06:25 and 06:26, and at 06:27 and 06:29 the chat told the owner
 * they were still unconfirmed and asked whether anyone had confirmed them: the only state it held was the one
 * from 06:07. A confirmation, rejection or withdrawal made anywhere else now reaches the next turn.
 *
 * <p>One indexed lookup per kind, read-only, bounded by what one conversation produced. A kind it does not know,
 * or a read that fails, leaves that item with the state it was produced with: never a reason for a turn to fail.
 */
@Component
public class ProducedStanding {

    /** The state of the version produced, or of the latest version when the chat did not learn which. */
    private record Lookup(String sql, boolean versioned) {
    }

    private static final Map<String, Lookup> LOOKUP = Map.of(
            "PERSONA", versioned("persona", "persona_version", "persona_id"),
            "EXPERIENCE", versioned("experience", "experience_version", "experience_id"),
            "PAIN", versioned("pain", "pain_version", "pain_id"),
            "KNOWLEDGE", versioned("knowledge_entry", "knowledge_version", "knowledge_id"),
            "DOMAIN", versioned("knowledge_domain", "knowledge_domain_version", "domain_id"),
            "LEARNING", versioned("learning", "learning_version", "learning_id"),
            "PAIN_RELATIONSHIP", new Lookup("select state from pain_relationship where public_id = ?", false));

    private static Lookup versioned(String entity, String versions, String key) {
        return new Lookup("select v.state from " + entity + " e join " + versions + " v on v." + key + " = e.id"
                + " where e.public_id = ? and (?::int is null or v.version = ?::int)"
                + " order by v.version desc limit 1", true);
    }

    private final JdbcTemplate jdbc;

    public ProducedStanding(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Public id → the state it has now, for each produced item the record could be read for. */
    public Map<String, String> now(List<ConsoleChatSession.Produced> produced) {
        var out = new HashMap<String, String>();
        for (var p : produced) {
            var lookup = p.kind() == null || p.publicId() == null ? null : LOOKUP.get(p.kind().toUpperCase());
            if (lookup == null) {
                continue;
            }
            try {
                var version = p.version() == null ? null : p.version().intValue();
                var states = lookup.versioned()
                        ? jdbc.queryForList(lookup.sql(), String.class, p.publicId(), version, version)
                        : jdbc.queryForList(lookup.sql(), String.class, p.publicId());
                if (!states.isEmpty() && states.getFirst() != null) {
                    out.put(p.publicId(), states.getFirst());
                }
            } catch (RuntimeException unreadable) {
                // Left as it was produced; the turn goes on.
            }
        }
        return out;
    }
}
