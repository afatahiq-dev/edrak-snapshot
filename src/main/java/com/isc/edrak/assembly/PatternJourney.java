package com.isc.edrak.assembly;

import com.isc.edrak.transaction.TransactionShape;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ADR-087: the journey follows the transaction pattern.
 *
 * <p>A transaction pattern ({@code TXP-}) says how value changes hands: who
 * takes part, the ordered steps (order, pay, hold, deliver, verify, release,
 * refund, dispute, settle), the money flow, and the trust and dispute rules.
 * Its steps are the flows a journey must carry; a pattern with no steps has
 * its exchanges as flows. Each flow has a key, {@code TXP-…#<order>} for a
 * step and {@code TXP-…#e<n>} for an exchange.
 *
 * <p>Two things are done here, both deterministic. A journey is derived from
 * the pattern when an agent names it and sends no steps: parties become
 * actors, flows become steps, each step a declared capability gap because a
 * pattern names no capability. And a journey is checked against it: a flow
 * is covered by a step that names its key in {@code covers}, or, when no step
 * names it, by a step whose actor is the flow's actor and whose sentence
 * holds the flow's action.
 */
public final class PatternJourney {

    /** One flow of a pattern: what must happen, by whom. */
    public record Flow(String key, String actor, String action, String kind) {

        /** The flow as a person reads it: "#2 bank holds the deposit (HOLD)". */
        public String said() {
            return key.substring(key.indexOf('#')) + " " + actor + " " + action + (kind == null ? "" : " (" + kind + ")");
        }
    }

    /** What a journey step offers for coverage: its id, who acts, its sentence, the flows it says it covers. */
    public record Covering(String id, String actor, String label, List<String> covers) {
    }

    /** One flow and the step that covers it, or null. */
    public record FlowCoverage(String key, String actor, String action, String kind, String coveredBy) {
    }

    private PatternJourney() {
    }

    /** The flows of one pattern: its steps in order, else its exchanges. */
    public static List<Flow> flows(String patternRef, List<TransactionShape.Step> steps,
                                   List<TransactionShape.Exchange> exchanges) {
        var out = new ArrayList<Flow>();
        if (steps != null && !steps.isEmpty()) {
            for (var i = 0; i < steps.size(); i++) {
                var s = steps.get(i);
                var order = s.order() == null ? i + 1 : s.order();
                out.add(new Flow(patternRef + "#" + order, s.actor(), s.action(), s.kind() == null ? null : s.kind().name()));
            }
            return out;
        }
        if (exchanges != null) {
            for (var i = 0; i < exchanges.size(); i++) {
                var x = exchanges.get(i);
                out.add(new Flow(patternRef + "#e" + (i + 1), x.from(),
                        "gives " + x.to() + " " + x.what() + (x.when() == null ? "" : " (" + x.when() + ")"), null));
            }
        }
        return out;
    }

    /**
     * A {@code covers} entry in full: {@code TXP-…#2} as it is; {@code #2}, {@code 2} or {@code e1} against the
     * pattern the journey names. Null when it names nothing.
     */
    public static String key(String covers, String patternRef) {
        if (covers == null || covers.isBlank()) {
            return null;
        }
        var c = covers.strip();
        if (c.toUpperCase(Locale.ROOT).startsWith("TXP-")) {
            var hash = c.indexOf('#');
            return hash < 0 ? null : c.substring(0, hash).toUpperCase(Locale.ROOT) + "#" + c.substring(hash + 1).toLowerCase(Locale.ROOT);
        }
        if (patternRef == null) {
            return null;
        }
        if (c.startsWith("#")) {
            c = c.substring(1);
        }
        return c.isEmpty() ? null : patternRef.toUpperCase(Locale.ROOT) + "#" + c.toLowerCase(Locale.ROOT);
    }

    /** Each flow, and the journey step that covers it: by its key first, else by actor and action. */
    public static List<FlowCoverage> coverage(List<Flow> flows, List<Covering> steps) {
        var out = new ArrayList<FlowCoverage>();
        for (var f : flows) {
            String by = null;
            for (var s : steps) {
                if (s.covers() != null && s.covers().stream().anyMatch(c -> f.key().equalsIgnoreCase(c))) {
                    by = s.id();
                    break;
                }
            }
            if (by == null) {
                for (var s : steps) {
                    if (said(s.actor()).equals(said(f.actor())) && said(s.label()).contains(said(f.action()))) {
                        by = s.id();
                        break;
                    }
                }
            }
            out.add(new FlowCoverage(f.key(), f.actor(), f.action(), f.kind(), by));
        }
        return out;
    }

    /** The flows no step covers. */
    public static List<FlowCoverage> uncovered(List<FlowCoverage> coverage) {
        return coverage.stream().filter(c -> c.coveredBy() == null).toList();
    }

    /** The chapter a kind of step belongs to. */
    public static String chapter(String kind) {
        if (kind == null) {
            return "";
        }
        return switch (kind) {
            case "ORDER", "OFFER", "ACCEPT" -> "Agreeing";
            case "PAY", "HOLD" -> "Paying";
            case "DELIVER", "VERIFY" -> "Handing over";
            case "RELEASE", "REFUND", "SETTLE" -> "Settling";
            case "DISPUTE" -> "When it goes wrong";
            default -> "";
        };
    }

    /**
     * The journey derived from a pattern's flows: one step per flow, in order, its actor the flow's party, its
     * sentence the flow's action, a declared gap (a pattern names no capability), each requiring what the one
     * before it produced and covering its flow.
     */
    public static List<Journey.Step> derive(List<Flow> flows) {
        if (flows.isEmpty()) {
            throw new IllegalArgumentException("The transaction pattern has no steps and no exchanges: there is "
                    + "nothing to derive a journey from. Send the steps.");
        }
        var out = new ArrayList<Journey.Step>();
        String before = null;
        for (var f : flows) {
            var n = f.key().substring(f.key().indexOf('#') + 1);
            var kind = f.kind() == null ? "exchange" : f.kind().toLowerCase(Locale.ROOT);
            var id = "flow_" + Journey.snake(n) + "_" + kind;
            var label = said(f.action()).startsWith(said(f.actor())) ? f.action() : f.actor() + " " + f.action();
            out.add(new Journey.Step(id, f.actor(), chapter(f.kind()), label, null, true,
                    before == null ? List.of() : List.of(before), List.of(id + "_done"), 0, null, List.of(f.key())));
            before = id + "_done";
        }
        return out;
    }

    /** The coverage as a tool result says it. */
    public static Map<String, Object> report(String patternRef, long version, String state, List<FlowCoverage> coverage) {
        var out = new LinkedHashMap<String, Object>();
        out.put("transactionPattern", patternRef);
        out.put("version", version);
        out.put("state", state);
        out.put("flows", coverage.size());
        out.put("covered", coverage.stream().filter(c -> c.coveredBy() != null)
                .map(c -> Map.of("flow", c.key(), "step", c.coveredBy())).toList());
        out.put("uncovered", uncovered(coverage).stream().map(c -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("flow", c.key());
            m.put("actor", c.actor());
            m.put("action", c.action());
            m.put("kind", c.kind() == null ? "" : c.kind());
            return m;
        }).toList());
        return out;
    }

    private static String said(String s) {
        return s == null ? "" : s.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }
}
