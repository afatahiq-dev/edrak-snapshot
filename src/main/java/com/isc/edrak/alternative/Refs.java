package com.isc.edrak.alternative;

import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** References as V159 holds them: what caused a link, an alternative or a comparison, and the ids it mints. */
final class Refs {

    /**
     * What a {@code causedBy} entry may be: a governed record's id (SUG-, PRA-, PAIN-, KN-, CHA-, DAL-…). Kept to the
     * shape alone: the other parts of the chain that mint PRA- and CHA- are built beside this one.
     */
    static final Pattern CAUSE = Pattern.compile("^[A-Z]{2,4}-\\d{8}$");

    /** The most causes one row carries. */
    static final int MOST = 32;

    private Refs() {
    }

    /** The causes, upper-cased, de-duplicated, in order; refused when one is not a record's id. */
    static List<String> causes(List<String> given) {
        var out = new LinkedHashSet<String>();
        for (var c : given == null ? List.<String>of() : given) {
            if (c == null || c.isBlank()) {
                continue;
            }
            var ref = c.strip().toUpperCase(Locale.ROOT);
            if (!CAUSE.matcher(ref).matches()) {
                throw new IllegalArgumentException("causedBy holds record ids like SUG-00000931 or PAIN-00000012; \""
                        + c.strip() + "\" is not one.");
            }
            out.add(ref);
        }
        if (out.size() > MOST) {
            throw new IllegalArgumentException("At most " + MOST + " causes.");
        }
        return List.copyOf(out);
    }

    /** The causes among {@code given} that are a record's id; the rest left out (the drafter's own reading). */
    static List<String> lenient(List<String> given) {
        var out = new LinkedHashSet<String>();
        for (var c : given == null ? List.<String>of() : given) {
            if (c != null && CAUSE.matcher(c.strip().toUpperCase(Locale.ROOT)).matches()) {
                out.add(c.strip().toUpperCase(Locale.ROOT));
            }
        }
        return out.stream().limit(MOST).toList();
    }

    static String next(JdbcTemplate jdbc, String prefix, String sequence) {
        var n = jdbc.queryForObject("SELECT nextval('" + sequence + "')", Long.class);
        return "%s-%08d".formatted(prefix, n);
    }

    static List<String> array(Array a) throws SQLException {
        var out = new ArrayList<String>();
        if (a == null) {
            return out;
        }
        for (var o : (Object[]) a.getArray()) {
            if (o != null) {
                out.add(String.valueOf(o));
            }
        }
        return out;
    }
}
