package com.isc.edrak.pain;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Who confirmed a pain version, on what authority (ADR-103 amendment 2, P1): read from its APPROVE decision in
 * {@code validation_record}, never guessed from who signed. Read for many versions at once.
 */
@Component
public class PainConfirmations {

    /** A version's confirmation: the function recorded and the basis it stands on. */
    public record Confirmation(String function, String basis) {
    }

    private final JdbcTemplate jdbc;

    public PainConfirmations(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The latest APPROVE decision of each version given that has one, by version id. */
    public Map<UUID, Confirmation> of(Collection<UUID> versionIds) {
        var out = new HashMap<UUID, Confirmation>();
        var ids = versionIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return out;
        }
        for (var chunk : chunks(ids)) {
            var marks = String.join(",", java.util.Collections.nCopies(chunk.size(), "?"));
            jdbc.query("""
                    select distinct on (canonical_object_id) canonical_object_id, decided_by_function,
                           under_rule_ref is not null as under_rule
                    from validation_record
                    where object_type = ? and decision = 'APPROVE' and canonical_object_id in (%s)
                    order by canonical_object_id, decided_at desc""".formatted(marks), rs -> {
                var function = rs.getString(2);
                out.put(rs.getObject(1, UUID.class),
                        new Confirmation(function, ConfirmationBasis.of(function, rs.getBoolean(3))));
            }, params(chunk));
        }
        return out;
    }

    private static Object[] params(List<UUID> chunk) {
        var params = new Object[chunk.size() + 1];
        params[0] = PainRegister.OBJECT_PAIN_VERSION;
        for (int i = 0; i < chunk.size(); i++) {
            params[i + 1] = chunk.get(i);
        }
        return params;
    }

    private static List<List<UUID>> chunks(List<UUID> ids) {
        var out = new java.util.ArrayList<List<UUID>>();
        for (int i = 0; i < ids.size(); i += 500) {
            out.add(ids.subList(i, Math.min(ids.size(), i + 500)));
        }
        return out;
    }
}
