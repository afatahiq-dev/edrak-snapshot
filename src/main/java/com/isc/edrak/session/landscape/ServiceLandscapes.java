package com.isc.edrak.session.landscape;

import com.isc.edrak.common.Classification;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.nextmove.NextMoveProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.sql.Array;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Reads a Nawaar conversation's {@link ServiceLandscape} off the sync's thread and keeps it, as {@code ExpertPains}
 * keeps its ranked pains: at most once per {@code edrak.sync-next-move.refresh} per conversation, one read at a time,
 * held in memory and read again after a restart. The sync's {@code LANDSCAPE} move reads only what is kept here.
 *
 * <p>What it reads, for the conversation's area (the first of its domain scope, as {@code ConversationFocus} takes
 * it): the services filed in the area and those this conversation proposed anywhere; the transaction patterns filed
 * in the area, proposed here, or naming one of those services; the area's live pains; and Helix's
 * transaction-pattern suggestions for the area that this conversation has not yet answered. Each within the
 * session's clearance. The newest wording of each object counts, proposed or confirmed: the gap closes the moment the
 * expert's answer is on the record, not when a person later confirms it.
 *
 * <p>This is not {@code DomainBreakdown}: that one is a reader's audited view of everything in the domain; this one
 * is a few unaudited, narrow reads EdrakQi makes for itself, and the same idea of a link — two services one pattern
 * names.
 *
 * <p>Only a business agent's conversation (Nawaar's): a customer conversation is not breaking a domain down.
 */
@Component
public class ServiceLandscapes {

    private static final Logger log = LoggerFactory.getLogger(ServiceLandscapes.class);

    /** The most of each kind one read holds: far more than a conversation's landscape needs. */
    private static final int MOST = 400;
    private static final int MOST_PAINS = 200;
    private static final int MOST_HELIX = 20;

    private final AgentSessionRepository sessions;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final LandscapeProperties properties;
    private final NextMoveProperties refresh;
    private final Clock clock;

    private final Map<String, ServiceLandscape> reads = new ConcurrentHashMap<>();
    private final Set<String> reading = ConcurrentHashMap.newKeySet();
    private final ExecutorService readers = Executors.newFixedThreadPool(2, runnable -> {
        var thread = new Thread(runnable, "edrak-landscape");
        thread.setDaemon(true);
        return thread;
    });

    public ServiceLandscapes(AgentSessionRepository sessions, JdbcTemplate jdbc, ObjectMapper json,
                             LandscapeProperties properties, NextMoveProperties refresh, Clock clock) {
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.json = json;
        this.properties = properties;
        this.refresh = refresh;
        this.clock = clock;
    }

    @PreDestroy
    void stop() {
        readers.shutdownNow();
    }

    /** A business agent's conversation with an area, with the switch on. */
    public boolean drives(AgentSession session) {
        return properties.enabled() && session != null && session.getAgentClass() == AgentClass.BUSINESS_AGENT
                && area(session) != null;
    }

    static String area(AgentSession session) {
        var scope = session.getDomainScope();
        return scope == null || scope.isEmpty() || scope.getFirst() == null || scope.getFirst().isBlank() ? null
                : scope.getFirst().strip().toLowerCase(Locale.ROOT);
    }

    /** What was last read for the conversation, or null before the first read lands. */
    public ServiceLandscape of(String sessionPublicId) {
        return reads.get(sessionPublicId);
    }

    /** Reads the conversation's landscape again off the caller's thread, unless it was read within the refresh. */
    public void refreshIfDue(AgentSession session) {
        if (!drives(session)) {
            return;
        }
        var id = session.getPublicId();
        var last = reads.get(id);
        if (last != null && last.readAt().plus(refresh.refresh()).isAfter(clock.instant())) {
            return;
        }
        if (!reading.add(id)) {
            return;
        }
        try {
            readers.submit(() -> {
                try {
                    readNow(id);
                } catch (RuntimeException failure) {
                    log.warn("{}: the service landscape was not read: {}", id, failure.getMessage());
                } finally {
                    reading.remove(id);
                }
            });
        } catch (RejectedExecutionException stopping) {
            reading.remove(id);
        }
    }

    /** Reads the conversation's landscape now, on the caller's thread, and keeps it; null when it has none. */
    public ServiceLandscape readNow(String sessionPublicId) {
        var session = sessions.findByPublicId(sessionPublicId).orElse(null);
        if (session == null || !drives(session)) {
            return null;
        }
        var area = area(session);
        var clearance = session.getClearance() == null ? Classification.INTERNAL : session.getClearance();
        var read = services(area, sessionPublicId, clearance);
        var serviceRefs = read.stream().map(ServiceLandscape.Service::ref).toArray(String[]::new);
        // The conversation's own business, once it has one: another conversation's proposals in the same area are
        // another business's account (1 November 2026, SES-00001239 and SES-00001240).
        var scope = ServiceLandscape.ownBusiness(read, patterns(area, sessionPublicId, serviceRefs, clearance),
                pains(area, sessionPublicId, clearance));
        var services = scope.services();
        var patterns = scope.patterns();
        var pains = scope.pains();
        var helix = helix(area, sessionPublicId, clearance);
        var humans = jdbc.queryForObject("select count(*) from agent_session_turn where session_id = ? "
                + "and role = 'HUMAN'", Integer.class, session.getId());
        var turns = humans == null ? 0 : humans;
        var landscape = new ServiceLandscape(area, clock.instant(), services, patterns, pains, turns,
                ServiceLandscape.gaps(services, patterns, pains, turns, helix));
        reads.put(sessionPublicId, landscape);
        return landscape;
    }

    // ── the reads ─────────────────────────────────────────────────────────

    private List<ServiceLandscape.Service> services(String area, String session, Classification clearance) {
        var rows = jdbc.query("""
                        select distinct on (s.id) s.public_id, v.name, v.classification, v.proposed_at,
                               v.experience_refs, v.state,
                               exists (select 1 from business_service_version m
                                       where m.service_id = s.id and m.origin_ref = ?) as mine
                        from business_service s join business_service_version v on v.service_id = s.id
                        where s.archived_at is null and v.state in ('CONFIRMED', 'PROPOSED')
                          and (s.domain_code = ? or exists (select 1 from business_service_version m
                                                            where m.service_id = s.id and m.origin_ref = ?))
                        order by s.id, v.version desc
                        limit ?""",
                (rs, n) -> readable(clearance, rs.getString("classification"))
                        ? new ServiceLandscape.Service(rs.getString("public_id"), rs.getString("name"),
                        rs.getBoolean("mine"), at(rs.getTimestamp("proposed_at")), strings(rs.getArray("experience_refs")),
                        "CONFIRMED".equals(rs.getString("state")))
                        : null,
                session, area, session, MOST);
        return rows.stream().filter(r -> r != null).toList();
    }

    private List<ServiceLandscape.Pattern> patterns(String area, String session, String[] serviceRefs,
                                                    Classification clearance) {
        var rows = jdbc.query("""
                        select distinct on (p.id) p.public_id, v.name, v.service_refs, v.money_flow, v.settlement,
                               v.classification, v.proposed_at, v.state,
                               exists (select 1 from transaction_pattern_version m
                                       where m.pattern_id = p.id and m.origin_ref = ?) as mine
                        from transaction_pattern p join transaction_pattern_version v on v.pattern_id = p.id
                        where p.archived_at is null and v.state in ('CONFIRMED', 'PROPOSED')
                          and (? = any(v.domain_codes) or v.service_refs && ?::text[]
                               or exists (select 1 from transaction_pattern_version m
                                          where m.pattern_id = p.id and m.origin_ref = ?))
                        order by p.id, v.version desc
                        limit ?""",
                (rs, n) -> readable(clearance, rs.getString("classification"))
                        ? new ServiceLandscape.Pattern(rs.getString("public_id"), rs.getString("name"),
                        strings(rs.getArray("service_refs")), rs.getString("money_flow"), rs.getString("settlement"),
                        rs.getBoolean("mine"), at(rs.getTimestamp("proposed_at")),
                        "CONFIRMED".equals(rs.getString("state")))
                        : null,
                session, area, serviceRefs, session, MOST);
        return rows.stream().filter(r -> r != null).toList();
    }

    private List<ServiceLandscape.Pain> pains(String area, String session, Classification clearance) {
        record Row(String ref, java.util.UUID id, String statement, boolean mine, Instant at, boolean confirmed) {
        }
        var rows = jdbc.query("""
                        select * from (
                            select distinct on (p.id) p.id, p.public_id, v.statement, v.classification, v.proposed_at,
                                   v.state,
                                   exists (select 1 from pain_observation o
                                           where o.pain_id = p.id and o.session_public_id = ?) as mine
                            from pain p join pain_version v on v.pain_id = p.id
                            where p.merged_into is null and p.archived_at is null
                              and v.state in ('CONFIRMED', 'PROPOSED') and v.area_code = ?
                              and not (v.state = 'PROPOSED' and v.origin = 'EXTERNAL_AGENT')
                            order by p.id, v.version desc) current
                        order by mine desc, proposed_at desc
                        limit ?""",
                (rs, n) -> readable(clearance, rs.getString("classification"))
                        ? new Row(rs.getString("public_id"), (java.util.UUID) rs.getObject("id"),
                        rs.getString("statement"), rs.getBoolean("mine"), at(rs.getTimestamp("proposed_at")),
                        "CONFIRMED".equals(rs.getString("state")))
                        : null,
                session, area, MOST_PAINS).stream().filter(r -> r != null).toList();
        if (rows.isEmpty()) {
            return List.of();
        }
        // Where each is felt: its standing edges to experiences, and the experiences agents brought it from.
        var felt = new HashMap<String, Set<String>>();
        var ids = rows.stream().map(r -> r.id().toString()).toArray(String[]::new);
        jdbc.query("""
                        select p.public_id as pain, e.public_id as experience
                        from pain_relationship r join pain p on p.id = r.pain_id join experience e on e.id = r.experience_id
                        where r.pain_id = any(?::uuid[]) and r.state in ('CONFIRMED', 'PROPOSED')
                        union
                        select o.pain_public_id, o.experience_ref from pain_observation o
                        where o.pain_id = any(?::uuid[]) and o.experience_ref is not null""",
                rs -> {
                    felt.computeIfAbsent(rs.getString("pain"), k -> new HashSet<>()).add(rs.getString("experience"));
                }, ids, ids);
        return rows.stream().map(r -> new ServiceLandscape.Pain(r.ref(), r.statement(), r.mine(), r.at(),
                felt.getOrDefault(r.ref(), Set.of()), r.confirmed())).toList();
    }

    private List<ServiceLandscape.Helix> helix(String area, String session, Classification clearance) {
        var rows = jdbc.query("""
                        select s.public_id, s.text, s.seen_in::text as seen_in, s.classification, s.created_at
                        from helix_suggestion s
                        where s.kind = 'TRANSACTION_PATTERN' and s.area_code = ?
                          and not exists (select 1 from helix_suggestion_outcome o
                                          where o.suggestion_id = s.id and o.session_public_id = ?)
                        order by s.created_at desc
                        limit ?""",
                (rs, n) -> readable(clearance, rs.getString("classification"))
                        ? new ServiceLandscape.Helix(rs.getString("public_id"), rs.getString("text"),
                        places(rs.getString("seen_in")), at(rs.getTimestamp("created_at")))
                        : null,
                area, session, MOST_HELIX);
        return rows.stream().filter(r -> r != null).toList();
    }

    /** Where Helix says it saw it: each place as given, an object's values joined. */
    private List<String> places(String seenIn) {
        if (seenIn == null) {
            return List.of();
        }
        try {
            var out = new ArrayList<String>();
            if (json.readValue(seenIn, Object.class) instanceof List<?> l) {
                for (var item : l) {
                    if (item instanceof Map<?, ?> m) {
                        out.add(String.join(", ", m.values().stream().filter(v -> v != null).map(String::valueOf)
                                .toList()));
                    } else if (item != null) {
                        out.add(String.valueOf(item));
                    }
                }
            }
            return out.stream().filter(s -> !s.isBlank()).toList();
        } catch (RuntimeException unreadable) {
            return List.of();
        }
    }

    private static boolean readable(Classification clearance, String classification) {
        try {
            return clearance.isAtLeastAsSensitiveAs(Classification.valueOf(classification));
        } catch (IllegalArgumentException | NullPointerException unknown) {
            return false;
        }
    }

    private static Instant at(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static List<String> strings(Array array) throws SQLException {
        return array == null ? List.of() : List.of((String[]) array.getArray());
    }
}
