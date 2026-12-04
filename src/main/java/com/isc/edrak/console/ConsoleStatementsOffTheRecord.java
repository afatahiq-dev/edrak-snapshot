package com.isc.edrak.console;

import com.isc.edrak.attention.StatementsOffTheRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Attention's question about transcripts and their records, answered from the
 * console's chats: the statements a person made in a chat, counted against
 * the HUMAN turns of the relationship session the chat writes to.
 */
@Component
class ConsoleStatementsOffTheRecord implements StatementsOffTheRecord {

    private final JdbcTemplate jdbc;

    ConsoleStatementsOffTheRecord(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Gap> gap() {
        for (var row : jdbc.queryForList("select count(*) as chats, sum(missing) as missing, "
                + "min(opened_at) as oldest from (select c.opened_at, "
                + "(select count(*) from jsonb_array_elements(c.transcript) e "
                + "   where e->>'speaker' = 'HUMAN' and (e->>'statement')::boolean) "
                + "- coalesce((select count(*) from agent_session s "
                + "   join agent_session_turn t on t.session_id = s.id "
                + "   where s.public_id = c.relationship_session_id and t.role = 'HUMAN'), 0) as missing "
                + "from console_chat c) x where missing > 0")) {
            var chats = row.get("chats") == null ? 0L : ((Number) row.get("chats")).longValue();
            if (chats == 0) {
                continue;
            }
            var missing = row.get("missing") == null ? 0L : ((Number) row.get("missing")).longValue();
            var oldest = row.get("oldest") instanceof java.sql.Timestamp ts ? ts.toInstant() : null;
            return Optional.of(new Gap(chats, missing, oldest));
        }
        return Optional.empty();
    }
}
