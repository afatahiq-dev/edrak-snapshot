package com.isc.edrak.chain;

import com.isc.edrak.common.Classification;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;

/** Reading a JDBC row map the way every chain contributor does. */
final class Rows {

    private Rows() {
    }

    static String str(Map<String, Object> row, String column) {
        var v = row.get(column);
        return v == null ? null : String.valueOf(v);
    }

    static Long lng(Map<String, Object> row, String column) {
        var v = row.get(column);
        if (v == null) {
            return null;
        }
        return v instanceof Number n ? n.longValue() : Long.valueOf(String.valueOf(v));
    }

    static Instant at(Map<String, Object> row, String column) {
        var v = row.get(column);
        if (v instanceof java.sql.Timestamp t) {
            return t.toInstant();
        }
        if (v instanceof OffsetDateTime o) {
            return o.toInstant();
        }
        return v instanceof Instant i ? i : null;
    }

    static Classification classification(Map<String, Object> row, String column) {
        var v = str(row, column);
        if (v == null) {
            return null;
        }
        try {
            return Classification.valueOf(v);
        } catch (IllegalArgumentException unknown) {
            return Classification.RESTRICTED;
        }
    }

    static String[] array(java.util.Collection<String> values) {
        return values.toArray(String[]::new);
    }
}
