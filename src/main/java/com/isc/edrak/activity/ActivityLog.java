package com.isc.edrak.activity;

import com.isc.edrak.governance.AuditActions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The audit record, read back as a log of what happened.
 *
 * <p>Read straight from {@code audit_event} with plain SQL, newest first, by
 * keyset: a page ends at a cursor of {@code occurred_at} and {@code id}, and
 * the next page starts strictly after it, so a row that arrives while someone
 * is paging back can neither be skipped nor shown twice. An offset could do
 * both.
 *
 * <p>Nothing is left out but secrets. No audit row written today carries one
 * (every key in the local store's 13,638 rows was checked on 10 October 2026),
 * but the record is written by sixty-odd call sites and will be written by
 * more; a detail key whose name says it is a credential is replaced in what
 * this returns, by the same names the wire capture redacts by.
 */
@Component
public class ActivityLog {

    /** One screen, unless asked for more. */
    static final int DEFAULT_LIMIT = 100;
    /** And never more than this in one answer. */
    static final int MOST = 500;
    /** Facet lists are for a filter menu, not a census. */
    static final int FACETS = 200;

    private static final String SECRET = "[redacted]";
    private static final List<String> LOOKS_LIKE_A_SECRET = List.of(
            "token", "secret", "password", "passphrase", "authorization", "credential",
            "apikey", "api_key", "privatekey", "private_key", "bearer", "cookie");

    /**
     * The actions that are looking, not doing: the one list retention deletes
     * by. A refused read is kept by {@code kind=acts} all the same: someone tried.
     */
    static final String READS = AuditActions.READ_PREDICATE;

    private static final String COLUMNS = "id, occurred_at, actor, actor_type, agent_id, action, object_type, "
            + "object_public_id, object_version, outcome, correlation_id, detail::text as detail";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ActivityLog(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** What a reader narrowed the log to. Every field is optional. */
    public record Filter(String actor, String actorType, String agentId, String action, String objectType,
                         String object, String outcome, Instant from, Instant to, List<String> exclude,
                         boolean actsOnly) {

        static Filter of(String actor, String actorType, String agentId, String action, String objectType,
                         String object, String outcome, String from, String to, String exclude, String kind) {
            return new Filter(blankToNull(actor), upper(actorType, "actorType", "HUMAN", "AGENT", "SYSTEM"),
                    blankToNull(agentId), blankToNull(action) == null ? null : action.trim().toUpperCase(Locale.ROOT),
                    blankToNull(objectType) == null ? null : objectType.trim().toUpperCase(Locale.ROOT),
                    blankToNull(object), upper(outcome, "outcome", "ALLOWED", "DENIED", "FAILED"),
                    instant(from, false), instant(to, true), prefixes(exclude), actsOnly(kind));
        }

        /** {@code kind=acts} leaves out every permitted read; everything else, or nothing, keeps them. */
        private static boolean actsOnly(String kind) {
            if (kind == null || kind.isBlank() || kind.trim().equalsIgnoreCase("all")) {
                return false;
            }
            if (kind.trim().equalsIgnoreCase("acts")) {
                return true;
            }
            throw new IllegalArgumentException("kind is 'acts' (changes and refusals) or 'all'; '" + kind + "' is neither.");
        }

        /** Action prefixes to leave out, comma-separated: the log's own readings drown what it is read for. */
        private static List<String> prefixes(String exclude) {
            if (exclude == null || exclude.isBlank()) {
                return List.of();
            }
            return java.util.Arrays.stream(exclude.split(","))
                    .map(String::trim).filter(p -> !p.isEmpty())
                    .map(p -> p.toUpperCase(Locale.ROOT)).limit(20).toList();
        }

        Map<String, Object> asDetail() {
            var out = new LinkedHashMap<String, Object>();
            put(out, "actor", actor);
            put(out, "actorType", actorType);
            put(out, "agentId", agentId);
            put(out, "action", action);
            put(out, "objectType", objectType);
            put(out, "object", object);
            put(out, "outcome", outcome);
            put(out, "from", from == null ? null : from.toString());
            put(out, "to", to == null ? null : to.toString());
            put(out, "exclude", exclude == null || exclude.isEmpty() ? null : String.join(",", exclude));
            put(out, "kind", actsOnly ? "acts" : null);
            return out;
        }

        private static void put(Map<String, Object> out, String key, Object value) {
            if (value != null) {
                out.put(key, value);
            }
        }

        void where(StringBuilder sql, List<Object> args) {
            if (actor != null) {
                sql.append(" and actor = ?");
                args.add(actor);
            }
            if (actorType != null) {
                sql.append(" and actor_type = ?");
                args.add(actorType);
            }
            if (agentId != null) {
                sql.append(" and agent_id = ?");
                args.add(agentId);
            }
            if (action != null) {
                // A prefix, so SESSION_ finds every act on a conversation.
                sql.append(" and action like ? escape '\\'");
                args.add(action.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
            }
            for (var prefix : exclude == null ? List.<String>of() : exclude) {
                sql.append(" and action not like ? escape '\\'");
                args.add(prefix.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
            }
            if (actsOnly) {
                sql.append(" and (outcome = 'DENIED' or not " + READS + ")");
            }
            if (objectType != null) {
                sql.append(" and object_type = ?");
                args.add(objectType);
            }
            if (object != null) {
                var asUuid = uuid(object);
                if (asUuid != null) {
                    sql.append(" and object_id = ?");
                    args.add(asUuid);
                } else {
                    sql.append(" and upper(object_public_id) = ?");
                    args.add(object.toUpperCase(Locale.ROOT));
                }
            }
            if (outcome != null) {
                sql.append(" and outcome = ?");
                args.add(outcome);
            }
            if (from != null) {
                sql.append(" and occurred_at >= ?");
                args.add(Timestamp.from(from));
            }
            if (to != null) {
                sql.append(" and occurred_at < ?");
                args.add(Timestamp.from(to));
            }
        }
    }

    /** A position in the log: the instant and id of the last row seen. Printed as {@code instant~id}. */
    public record Cursor(Instant at, UUID id) {

        static Cursor parse(String text) {
            if (text == null || text.isBlank()) {
                return null;
            }
            var cut = text.trim().lastIndexOf('~');
            try {
                if (cut < 0) {
                    return new Cursor(Instant.parse(text.trim()), new UUID(Long.MAX_VALUE, Long.MAX_VALUE));
                }
                return new Cursor(Instant.parse(text.substring(0, cut).trim()), UUID.fromString(text.substring(cut + 1).trim()));
            } catch (DateTimeParseException | IllegalArgumentException bad) {
                throw new IllegalArgumentException("A cursor is the 'next' value a page of activity returned "
                        + "(an instant, '~', and a row id); '" + text + "' is not one.");
            }
        }

        @Override
        public String toString() {
            return at + "~" + id;
        }
    }

    /** Newest first, starting strictly before {@code before} when given. */
    public List<ActivityRow> page(Filter filter, Cursor before, int limit) {
        var sql = new StringBuilder("select " + COLUMNS + " from audit_event where 1 = 1");
        var args = new ArrayList<Object>();
        filter.where(sql, args);
        if (before != null) {
            sql.append(" and (occurred_at, id) < (?, ?)");
            args.add(Timestamp.from(before.at()));
            args.add(before.id());
        }
        sql.append(" order by occurred_at desc, id desc limit ?");
        args.add(limit);
        return jdbc.query(sql.toString(), this::row, args.toArray());
    }

    /**
     * Oldest first, every row from {@code since} on (inclusive of its instant),
     * for the live tail. The caller removes what it has already sent.
     */
    List<ActivityRow> since(Filter filter, Instant since, int limit) {
        var sql = new StringBuilder("select " + COLUMNS + " from audit_event where occurred_at >= ?");
        var args = new ArrayList<Object>();
        args.add(Timestamp.from(since));
        filter.where(sql, args);
        sql.append(" order by occurred_at asc, id asc limit ?");
        args.add(limit);
        return jdbc.query(sql.toString(), this::row, args.toArray());
    }

    /** The newest position in the log, or a position at {@code now} when it is empty. */
    Cursor newest(Instant now) {
        var rows = jdbc.query("select occurred_at, id from audit_event order by occurred_at desc, id desc limit 1",
                (rs, n) -> new Cursor(rs.getTimestamp(1).toInstant(), (UUID) rs.getObject(2)));
        return rows.isEmpty() ? new Cursor(now, new UUID(0L, 0L)) : rows.getFirst();
    }

    public ActivityFacets facets() {
        return new ActivityFacets(
                // By actor and identity: one subject has acted both as a person and through agent credentials.
                counted("select actor as v, actor_type as t, agent_id as a, count(*) as n from audit_event "
                        + "group by actor, actor_type, agent_id order by n desc, actor limit " + FACETS, true),
                counted("select action as v, count(*) as n from audit_event group by action order by n desc, action limit " + FACETS, false),
                counted("select object_type as v, count(*) as n from audit_event where object_type is not null "
                        + "group by object_type order by n desc, object_type limit " + FACETS, false),
                counted("select agent_id as v, count(*) as n from audit_event where agent_id is not null "
                        + "group by agent_id order by n desc, agent_id limit " + FACETS, false),
                count("select count(*) from audit_event"),
                count("select count(*) from audit_event where outcome = 'DENIED'"));
    }

    private List<ActivityFacets.Counted> counted(String sql, boolean withActor) {
        return jdbc.query(sql, (rs, n) -> new ActivityFacets.Counted(rs.getString("v"), rs.getLong("n"),
                withActor ? rs.getString("t") : null, withActor ? rs.getString("a") : null));
    }

    private long count(String sql) {
        var n = jdbc.queryForObject(sql, Long.class);
        return n == null ? 0L : n;
    }

    private ActivityRow row(ResultSet rs, int n) throws SQLException {
        var version = rs.getObject("object_version");
        return new ActivityRow(
                rs.getObject("id").toString(),
                rs.getTimestamp("occurred_at").toInstant(),
                rs.getString("actor"),
                rs.getString("actor_type"),
                rs.getString("agent_id"),
                rs.getString("action"),
                rs.getString("object_type"),
                rs.getString("object_public_id"),
                version == null ? null : ((Number) version).longValue(),
                rs.getString("outcome"),
                rs.getString("correlation_id"),
                detail(rs.getString("detail")));
    }

    private Object detail(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return withoutSecrets(json.readValue(text, Object.class));
        } catch (RuntimeException unreadable) {
            // jsonb is always valid JSON; this is for a driver that hands back something else.
            return Map.of("unreadable", true);
        }
    }

    /** Every key, at any depth, whose name says it holds a credential. */
    @SuppressWarnings("unchecked")
    static Object withoutSecrets(Object value) {
        if (value instanceof Map<?, ?> map) {
            var safe = new LinkedHashMap<String, Object>();
            ((Map<String, Object>) map).forEach((key, inner) ->
                    safe.put(key, looksLikeASecret(key) && inner != null ? SECRET : withoutSecrets(inner)));
            return safe;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(ActivityLog::withoutSecrets).toList();
        }
        return value;
    }

    static boolean looksLikeASecret(String name) {
        var plain = name.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
        return LOOKS_LIKE_A_SECRET.stream().anyMatch(s -> plain.contains(s.replace("_", "")));
    }

    static int limit(Integer asked) {
        if (asked == null) {
            return DEFAULT_LIMIT;
        }
        return Math.max(1, Math.min(MOST, asked));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String upper(String s, String name, String... allowed) {
        var v = blankToNull(s);
        if (v == null) {
            return null;
        }
        var up = v.toUpperCase(Locale.ROOT);
        for (var a : allowed) {
            if (a.equals(up)) {
                return up;
            }
        }
        throw new IllegalArgumentException(name + " is one of " + String.join(", ", allowed) + "; '" + s + "' is not.");
    }

    /** An instant, or a date: a 'to' date means the whole of that day. */
    private static Instant instant(String s, boolean endOfDay) {
        var v = blankToNull(s);
        if (v == null) {
            return null;
        }
        try {
            return Instant.parse(v);
        } catch (DateTimeParseException notAnInstant) {
            try {
                var day = LocalDate.parse(v);
                return (endOfDay ? day.plusDays(1) : day).atStartOfDay(ZoneOffset.UTC).toInstant();
            } catch (DateTimeParseException notADate) {
                throw new IllegalArgumentException("'from' and 'to' are an instant (2026-10-10T08:00:00Z) "
                        + "or a date (2026-10-10); '" + s + "' is neither.");
            }
        }
    }

    private static UUID uuid(String s) {
        try {
            return s.length() == 36 ? UUID.fromString(s) : null;
        } catch (IllegalArgumentException notOne) {
            return null;
        }
    }
}
