package com.isc.edrak.geometry;

import java.util.ArrayList;
import java.util.List;

/**
 * A prepared set of sentences that differ by one factor at a time.
 *
 * <p>The directive asks for controlled probes changing one factor at a time —
 * actor, action, object, domain, goal, state or negation, friction, outcome,
 * urgency, emotion. <strong>The sentences are ISC's to write.</strong> This is
 * the harness that runs them through the same encoder and the same index a
 * conversation uses, and captures the point and the neighbourhood each one
 * lands in. It knows nothing about what the factors mean, and the factor is a
 * free label for exactly that reason: a harness that enumerated the factors
 * would be a claim about the vocabulary, and the vocabulary is frozen and not
 * engineering's.
 *
 * <p>The one-factor discipline is expressed, not enforced. A probe names the
 * baseline it varies from and the single factor it varies; whether the
 * sentences honour that is a matter of how they were written, and
 * {@link #describeViolations()} reports what can be checked mechanically — a
 * baseline that does not exist, a factor changed twice under one id — so a
 * malformed set is caught before it is run rather than after it is analysed.
 *
 * @param name        names the run and the rows it produces
 * @param description what this set is varying and why, for whoever reads the
 *                    export a year from now
 * @param domains     optional domain restriction on the neighbourhood search
 * @param objectType  which plane to search: KNOWLEDGE or EXPERIENCE
 * @param probes      the sentences, in the order they should be run
 */
public record ProbeSet(String name, String description, List<String> domains, String objectType,
                       List<Probe> probes) {

    public ProbeSet {
        name = name == null || name.isBlank() ? "unnamed-probe-set" : name.strip();
        domains = domains == null ? List.of() : List.copyOf(domains);
        probes = probes == null ? List.of() : List.copyOf(probes);
    }

    /**
     * One sentence.
     *
     * @param id       unique within the set; the baseline of others points here
     * @param factor   the single thing this sentence changes from its baseline;
     *                 {@code baseline} for the sentence others vary from
     * @param baseline the id of the sentence this one varies from, or null for
     *                 a baseline
     * @param language BCP-47, recorded because the perception is bilingual and
     *                 a point's language is part of where it landed
     * @param text     the sentence, exactly as it should reach the encoder
     */
    public record Probe(String id, String factor, String baseline, String language, String text) {
    }

    /**
     * What is wrong with this set, mechanically. Empty means it is runnable —
     * not that the sentences are well chosen, which no code can tell.
     */
    public List<String> describeViolations() {
        var problems = new ArrayList<String>();
        var ids = new java.util.HashSet<String>();
        var baselines = new java.util.HashSet<String>();
        for (var probe : probes) {
            if (probe.id() == null || probe.id().isBlank()) {
                problems.add("A probe has no id.");
                continue;
            }
            if (!ids.add(probe.id())) {
                problems.add("Two probes share the id " + probe.id() + ".");
            }
            if (probe.text() == null || probe.text().isBlank()) {
                problems.add("Probe " + probe.id() + " has no text.");
            }
            if (probe.baseline() == null) {
                baselines.add(probe.id());
            }
        }
        for (var probe : probes) {
            if (probe.baseline() != null && !ids.contains(probe.baseline())) {
                problems.add("Probe " + probe.id() + " varies from " + probe.baseline()
                        + ", which is not in this set.");
            }
            if (probe.baseline() != null && (probe.factor() == null || probe.factor().isBlank())) {
                problems.add("Probe " + probe.id() + " varies from " + probe.baseline()
                        + " without naming the factor it changes.");
            }
        }
        if (!probes.isEmpty() && baselines.isEmpty()) {
            problems.add("No probe is a baseline, so nothing in this set is a controlled change.");
        }
        return problems;
    }
}
