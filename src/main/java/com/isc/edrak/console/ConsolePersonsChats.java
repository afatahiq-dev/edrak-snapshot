package com.isc.edrak.console;

import com.isc.edrak.session.continuity.PersonsChats;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * Continuity's question, answered from the console's chats: the chats a person opened (ADR-091) — never one whose
 * relationship session is a test run or was discarded, so nothing filed from it is anyone's initiation.
 */
@Component
class ConsolePersonsChats implements PersonsChats {

    private final JdbcTemplate jdbc;

    ConsolePersonsChats(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<String, String> chatsOf(String sub) {
        var out = new HashMap<String, String>();
        jdbc.query("""
                        select c.id, c.relationship_session_id from console_chat c
                        where c.opened_by = ?
                          and not exists (select 1 from agent_session s where s.public_id = c.relationship_session_id
                                          and (s.test_run_at is not null or s.discarded_at is not null))""",
                (RowCallbackHandler) rs -> out.put(rs.getString(1), rs.getString(2)), sub);
        return out;
    }
}
