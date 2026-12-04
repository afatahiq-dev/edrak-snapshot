package com.isc.edrak.opportunity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The candidate rule (BAIP-001 §12A.2 CANDIDATE; D-10; ADR-057; ADR-072),
 * deterministic: a demanded experience is a candidate when
 * <ol>
 *   <li>it has a <b>confirmed pain</b>: a pain a person confirmed, related to it
 *       ({@code FELT_IN}, {@code FELT_LEAVING}, {@code FELT_ENTERING} or
 *       {@code REMOVES}, the edge proposed or confirmed);</li>
 *   <li>it has at least one <b>challenge</b>: knowledge tagged to an ECD-001
 *       facet ({@code facet:<code>}) and bound to it;</li>
 *   <li>it has <b>demand</b>, met by either path:
 *     <ul>
 *       <li><b>experts</b>: at least {@code EDRAK_OPPORTUNITY_MIN_EXPERTS}
 *           (default 2) named it, from separate sealed sessions (directed, or a business agent's MCP relationship); or</li>
 *       <li><b>customers</b> (ADR-072): at least
 *           {@code EDRAK_OPPORTUNITY_MIN_CUSTOMERS} (default 3) distinct persons
 *           Labeeb observed with a confirmed pain related to it.</li>
 *     </ul></li>
 * </ol>
 * The thresholds are configuration, not governed (D-10, ADR-072): the owner may
 * change them, and will later have an authority in the enterprise confirm them.
 * Nothing here estimates; every number is counted from the record, and the
 * wire says which path met the demand and the counts of both.
 */
public final class CandidateRule {

    public static final String CONFIRMED_PAIN = "CONFIRMED_PAIN";
    public static final String CHALLENGE = "CHALLENGE";
    /** The demand check (ADR-072): met by {@link #EXPERTS} or {@link #CUSTOMERS}. Was the experts check alone. */
    public static final String DEMAND = "DEMAND";
    /** The expert path of the demand check: sealed directed sessions (§12A.1) and business agents' sealed MCP relationships. */
    public static final String EXPERTS = "EXPERTS";
    /** The customer path of the demand check: distinct persons Labeeb observed (ADR-072). */
    public static final String CUSTOMERS = "CUSTOMERS";

    private CandidateRule() {
    }

    /** One check of the rule. */
    public record Check(String code, boolean met, String detail) {
    }

    /**
     * The rule's verdict on one experience.
     *
     * @param demand the demand check in full: which path met it ({@code metBy}) and the counts of both
     */
    public record Verdict(boolean holds, List<Check> checks, Map<String, Object> demand) {

        public Map<String, Object> wire() {
            var out = new LinkedHashMap<String, Object>();
            out.put("holds", holds);
            out.put("checks", checks.stream().map(c -> Map.of("code", c.code(), "met", c.met(), "detail", c.detail()))
                    .toList());
            out.put("demand", demand);
            out.put("rule", "a confirmed pain, at least one challenge tagged to an ECD-001 facet, and demand: the "
                    + "minimum number of experts from separate sealed sessions, or the minimum number of distinct "
                    + "customers Labeeb observed with a confirmed pain related to it (BAIP-001 §12A.2, D-10, ADR-072)");
            return out;
        }
    }

    /**
     * @param confirmedPains the confirmed pains related to the experience
     * @param challenges     the challenges tagged to an ECD-001 facet and bound to it
     * @param demand         its demand: experts from sealed directed sessions and MCP relationships, customers from Labeeb's observations
     * @param minExperts     {@code EDRAK_OPPORTUNITY_MIN_EXPERTS}
     * @param minCustomers   {@code EDRAK_OPPORTUNITY_MIN_CUSTOMERS}
     */
    public static Verdict decide(int confirmedPains, int challenges, DemandLedger.Demand demand, int minExperts,
                                 int minCustomers) {
        var experts = demand == null ? 0 : demand.experts().size();
        var sessions = demand == null ? 0 : demand.sessions().size();
        var customers = demand == null ? 0 : demand.customers().size();
        var byExperts = experts >= minExperts && sessions >= minExperts;
        var byCustomers = customers >= minCustomers;
        var metBy = new ArrayList<String>();
        if (byExperts) {
            metBy.add(EXPERTS);
        }
        if (byCustomers) {
            metBy.add(CUSTOMERS);
        }
        var counts = experts + " expert(s) in " + sessions + " sealed session(s), " + minExperts
                + " needed (EDRAK_OPPORTUNITY_MIN_EXPERTS); " + customers + " distinct customer(s) observed by Labeeb, "
                + minCustomers + " needed (EDRAK_OPPORTUNITY_MIN_CUSTOMERS)";
        var checks = new ArrayList<Check>();
        checks.add(new Check(CONFIRMED_PAIN, confirmedPains > 0, confirmedPains + " confirmed pain(s) related to it"));
        checks.add(new Check(CHALLENGE, challenges > 0, challenges + " challenge(s) tagged to an ECD-001 facet"));
        checks.add(new Check(DEMAND, !metBy.isEmpty(), (metBy.isEmpty() ? "not met: "
                : "met by " + String.join(" and ", metBy).toLowerCase(java.util.Locale.ROOT) + ": ") + counts));
        var block = new LinkedHashMap<String, Object>();
        block.put("metBy", List.copyOf(metBy));
        block.put("experts", Map.of("count", experts, "sessions", sessions, "needed", minExperts, "met", byExperts));
        block.put("customers", Map.of("count", customers, "needed", minCustomers, "met", byCustomers));
        return new Verdict(checks.stream().allMatch(Check::met), List.copyOf(checks), block);
    }
}
