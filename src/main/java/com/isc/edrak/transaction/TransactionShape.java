package com.isc.edrak.transaction;

import org.springframework.ai.mcp.annotation.McpToolParam;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The parts a transaction pattern is made of (ADR-070): who takes part, who
 * gives what to whom and when, the ordered steps, and who carries which risk.
 * Held as JSON on the version and read back into these records.
 */
public final class TransactionShape {

    private TransactionShape() {
    }

    /** What a step does to the value in hand. */
    public enum StepKind {
        ORDER, OFFER, ACCEPT, PAY, HOLD, DELIVER, VERIFY, RELEASE, REFUND, DISPUTE, SETTLE, OTHER
    }

    /** A party to the transaction: the shopkeeper, the supplier, the courier, ISC. */
    public record Party(String role, @McpToolParam(required = false) String description) {
        public Party {
            role = required(role, "A party needs its role.");
            description = optional(description);
        }
    }

    /** Value given by {@code from} to {@code to}: {@code what}, and {@code when}. */
    public record Exchange(String from, String to, String what, @McpToolParam(required = false) String when) {
        public Exchange {
            from = required(from, "An exchange names who gives.");
            to = required(to, "An exchange names who receives.");
            what = required(what, "An exchange names what is given.");
            when = optional(when);
        }
    }

    /**
     * One step, in order; {@code order} is assigned by position when left out,
     * and {@code kind} is OTHER. Optional in the tool schema too, which reads
     * {@code McpToolParam} on the components.
     */
    public record Step(@McpToolParam(required = false) Integer order, String actor, String action,
                       @McpToolParam(required = false) StepKind kind) {
        public Step {
            actor = required(actor, "A step names who acts.");
            action = required(action, "A step names what is done.");
            kind = kind == null ? StepKind.OTHER : kind;
        }
    }

    /** A risk, and who carries it. */
    public record RiskCarrier(String risk, String carriedBy) {
        public RiskCarrier {
            risk = required(risk, "A risk carrier names the risk.");
            carriedBy = required(carriedBy, "A risk carrier names who carries it.");
        }
    }

    static String required(String value, String refusal) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(refusal);
        }
        return value.strip();
    }

    static String optional(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    // ---- JSON shapes, as the version stores them ----------------------------

    static Map<String, Object> json(Party p) {
        var m = new LinkedHashMap<String, Object>();
        m.put("role", p.role());
        m.put("description", p.description());
        return m;
    }

    static Map<String, Object> json(Exchange e) {
        var m = new LinkedHashMap<String, Object>();
        m.put("from", e.from());
        m.put("to", e.to());
        m.put("what", e.what());
        m.put("when", e.when());
        return m;
    }

    static Map<String, Object> json(Step s) {
        var m = new LinkedHashMap<String, Object>();
        m.put("order", s.order());
        m.put("actor", s.actor());
        m.put("action", s.action());
        m.put("kind", s.kind().name());
        return m;
    }

    static Map<String, Object> json(RiskCarrier r) {
        var m = new LinkedHashMap<String, Object>();
        m.put("risk", r.risk());
        m.put("carriedBy", r.carriedBy());
        return m;
    }

    static List<Party> parties(List<Map<String, Object>> rows) {
        return rows == null ? List.of() : rows.stream()
                .map(m -> new Party(str(m, "role"), str(m, "description"))).toList();
    }

    static List<Exchange> exchanges(List<Map<String, Object>> rows) {
        return rows == null ? List.of() : rows.stream()
                .map(m -> new Exchange(str(m, "from"), str(m, "to"), str(m, "what"), str(m, "when"))).toList();
    }

    static List<Step> steps(List<Map<String, Object>> rows) {
        return rows == null ? List.of() : rows.stream()
                .map(m -> new Step(m.get("order") instanceof Number n ? n.intValue() : null, str(m, "actor"),
                        str(m, "action"), StepKind.valueOf(str(m, "kind")))).toList();
    }

    static List<RiskCarrier> riskCarriers(List<Map<String, Object>> rows) {
        return rows == null ? List.of() : rows.stream()
                .map(m -> new RiskCarrier(str(m, "risk"), str(m, "carriedBy"))).toList();
    }

    private static String str(Map<String, Object> m, String key) {
        var v = m.get(key);
        return v == null ? null : String.valueOf(v);
    }
}
