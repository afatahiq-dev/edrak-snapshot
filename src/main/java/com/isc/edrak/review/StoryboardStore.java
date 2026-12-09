package com.isc.edrak.review;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * How an assembly is shown: per step, who acts, in which chapter, the action
 * in one sentence - kept beside the EAL, never inside it. The EAL stays the
 * validated, canonical document; the storyboard is what a person sees.
 * Written by every surface that proposes a journey as steps (ADR-083), and
 * cited with the hand-off so a design can be replayed (ADR-089 amendment 1).
 */
@Component
public class StoryboardStore {

    /**
     * One step's presentation, and the flows of a transaction pattern it says it carries
     * ({@code TXP-…#<order>}, ADR-087; empty when it says none).
     */
    public record Step(String id, String actor, String phase, String label, List<String> covers) {

        public Step(String id, String actor, String phase, String label) {
            this(id, actor, phase, label, List.of());
        }

        public Step {
            covers = covers == null ? List.of() : List.copyOf(covers);
        }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    public StoryboardStore(JdbcTemplate jdbc, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    /** Keeps the presentation fields of a propose-assembly input: actor, phase, label per step. */
    @SuppressWarnings("unchecked")
    public void save(String assemblyPublicId, long version, Map<String, Object> input, String by) {
        var steps = new java.util.ArrayList<Map<String, Object>>();
        if (input.get("steps") instanceof List<?> list) {
            for (var o : list) {
                if (o instanceof Map<?, ?> m) {
                    var step = new java.util.LinkedHashMap<String, Object>();
                    step.put("id", String.valueOf(m.get("id")).strip().toLowerCase().replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", ""));
                    step.put("actor", m.get("actor") == null ? "" : String.valueOf(m.get("actor")).strip());
                    step.put("phase", m.get("phase") == null ? "" : String.valueOf(m.get("phase")).strip());
                    step.put("label", m.get("label") == null ? "" : String.valueOf(m.get("label")).strip());
                    if (m.get("covers") instanceof List<?> covers && !covers.isEmpty()) {
                        step.put("covers", covers.stream().filter(java.util.Objects::nonNull).map(String::valueOf).toList());
                    }
                    steps.add(step);
                }
            }
        }
        var doc = Map.of("steps", steps, "intent", input.get("intent") == null ? "" : String.valueOf(input.get("intent")));
        jdbc.update("INSERT INTO assembly_storyboard (assembly_public_id, version, storyboard, created_by, created_at) VALUES (?, ?, ?::jsonb, ?, ?) "
                        + "ON CONFLICT (assembly_public_id, version) DO UPDATE SET storyboard = EXCLUDED.storyboard",
                assemblyPublicId, version, json.writeValueAsString(doc), by, Timestamp.from(clock.instant()));
    }

    @SuppressWarnings("unchecked")
    public Optional<Map<String, Step>> find(String assemblyPublicId, long version) {
        var rows = jdbc.queryForList("SELECT storyboard::text AS s FROM assembly_storyboard WHERE assembly_public_id = ? AND version = ?", assemblyPublicId, version);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        var doc = json.readValue(String.valueOf(rows.get(0).get("s")), Map.class);
        var out = new java.util.LinkedHashMap<String, Step>();
        if (doc.get("steps") instanceof List<?> list) {
            for (var o : list) {
                if (o instanceof Map<?, ?> m) {
                    var covers = m.get("covers") instanceof List<?> c
                            ? c.stream().filter(java.util.Objects::nonNull).map(String::valueOf).toList() : List.<String>of();
                    out.put(String.valueOf(m.get("id")), new Step(String.valueOf(m.get("id")), String.valueOf(m.get("actor")), String.valueOf(m.get("phase")), String.valueOf(m.get("label")), covers));
                }
            }
        }
        return Optional.of(out);
    }
}
