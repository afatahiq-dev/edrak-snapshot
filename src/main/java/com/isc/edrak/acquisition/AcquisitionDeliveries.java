package com.isc.edrak.acquisition;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

/**
 * Which acquisition request was put to which conversation, and why (V083,
 * ADR-065).
 *
 * <p>The other half of offering a question only where it belongs: an answer
 * is accepted from the conversation it was put to. Until this ledger existed
 * EdrakQi could not tell — the only trace was the prose of an intervention —
 * so an answer to any open id was docked from anywhere, and on 10 October
 * 2026 four sentences of a takaful customer were filed as an advertising
 * marketplace's evidence.
 *
 * <p>Nothing is backfilled. The deliveries made before V083 were the domain
 * broadcasts ADR-065 retires; counting them as "put to that conversation"
 * would re-admit exactly the answers it exists to refuse.
 */
@Component
public class AcquisitionDeliveries {

    private final JdbcTemplate jdbc;

    public AcquisitionDeliveries(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Records that the request was offered to the conversation; a repeat is a no-op. */
    public void offered(AcquisitionRequest request, String sessionPublicId, String sessionSubject,
                        ConversationSubject.Basis basis, Instant at) {
        jdbc.update("""
                        insert into acquisition_delivery
                            (id, request_public_id, for_cycle, session_public_id, session_subject, basis, delivered_at)
                        values (?, ?, ?, ?, ?, ?, ?)
                        on conflict (request_public_id, session_public_id) do nothing
                        """,
                UUID.randomUUID(), request.getPublicId(), request.getForCycle(), sessionPublicId,
                sessionSubject == null ? "" : sessionSubject, basis.name(), Timestamp.from(at));
    }

    /** Whether the request was put to this conversation. */
    public boolean wasOfferedTo(String requestPublicId, String sessionPublicId) {
        var n = jdbc.queryForObject(
                "select count(*) from acquisition_delivery where request_public_id = ? and session_public_id = ?",
                Long.class, requestPublicId, sessionPublicId);
        return n != null && n > 0;
    }

    /** Whether the request was put to any conversation of this credential subject. */
    public boolean wasOfferedToSubject(String requestPublicId, String subject) {
        var n = jdbc.queryForObject(
                "select count(*) from acquisition_delivery where request_public_id = ? and session_subject = ?",
                Long.class, requestPublicId, subject);
        return n != null && n > 0;
    }

    /** How many acquisition messages this conversation has been sent, by any route. */
    public int messagesIn(String sessionPublicId) {
        var n = jdbc.queryForObject("""
                        select count(*) from agent_session_event e join agent_session s on s.id = e.session_id
                        where s.public_id = ? and e.event_type = 'INTERVENTION'
                          and e.payload ->> 'type' = 'ACQUISITION_REQUEST'
                        """,
                Long.class, sessionPublicId);
        return n == null ? 0 : n.intValue();
    }
}
