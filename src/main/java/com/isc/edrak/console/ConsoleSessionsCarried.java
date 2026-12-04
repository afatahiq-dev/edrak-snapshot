package com.isc.edrak.console;

import com.isc.edrak.session.winddown.ConsoleCarriedSessions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.Set;

/** The wind-down's question, answered from the console's chats: the sessions they carry (ADR-067). */
@Component
class ConsoleSessionsCarried implements ConsoleCarriedSessions {

    private final JdbcTemplate jdbc;

    ConsoleSessionsCarried(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Set<String> sessionIds() {
        return new HashSet<>(jdbc.queryForList(
                "select relationship_session_id from console_chat where relationship_session_id is not null", String.class));
    }
}
