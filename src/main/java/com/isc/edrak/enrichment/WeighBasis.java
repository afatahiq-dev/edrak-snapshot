package com.isc.edrak.enrichment;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Why a pain is weighed (ADR-090), kept as {@code input->>'basis'} on its PAIN_WEIGHT request. Each basis is asked at
 * most once per pain version ({@code ux_enrichment_pain_weight_once}, V133).
 *
 * <ul>
 *   <li>{@link #NEW}: a pain brought that is not on the list (ADR-053 amendment 2); every request before V133;</li>
 *   <li>{@link #CONFIRMED}: a person confirmed it;</li>
 *   <li>{@link #CATCHUP}: the hourly catch-up of confirmed pains never weighed with the world view;</li>
 *   <li>{@link #REVISED}: a pending pain reworded on the person's words ({@code edrak.revise_pain}, a correction
 *       that supersedes it): the new wording is weighed as the NEW one was (23 November 2026: STRENGTHEN_PAIN said
 *       "the new wording is weighed again", and nothing weighed it);</li>
 *   <li>{@code DEMAND:n}: the people who met it at least doubled since it was last weighed and grew by three or
 *       more, or crossed the customers a candidate needs; n is how many there are now.</li>
 * </ul>
 */
public final class WeighBasis {

    public static final String NEW = "NEW";
    public static final String CONFIRMED = "CONFIRMED";
    public static final String CATCHUP = "CATCHUP";
    public static final String REVISED = "REVISED";
    static final String DEMAND = "DEMAND:";
    private static final Pattern VALID = Pattern.compile("^(NEW|CONFIRMED|CATCHUP|REVISED|DEMAND:[0-9]+)$");

    private WeighBasis() {
    }

    public static String demand(int people) {
        return DEMAND + Math.max(0, people);
    }

    /** The basis given, NEW when none; an unknown one is refused. */
    public static String of(String basis) {
        if (basis == null || basis.isBlank()) {
            return NEW;
        }
        var b = basis.strip();
        if (!VALID.matcher(b).matches()) {
            throw new IllegalArgumentException("Unknown basis for weighing a pain: " + basis);
        }
        return b;
    }

    /** The basis a request was asked on; NEW for one recorded before V133. */
    static String of(Map<String, Object> input) {
        var b = input == null ? null : input.get("basis");
        return b == null ? NEW : String.valueOf(b);
    }

    /** Whether the weighing is of a pain a person confirmed. */
    static boolean confirmed(String basis) {
        return !pending(basis);
    }

    /** Whether the weighing is of a wording still pending, NEW or REVISED: the bases a failed ask is retried on. */
    static boolean pending(String basis) {
        var b = basis == null || basis.isBlank() ? NEW : basis.strip();
        return NEW.equals(b) || REVISED.equals(b);
    }

    /**
     * Whether a weighing on demand is due (ADR-090): the people who met the pain at least doubled and grew by three or
     * more since it was last weighed, or they reached {@code minCustomers} now and were fewer then.
     *
     * @param then the people when it was last weighed
     * @param now  the people now
     */
    public static boolean demandDue(int then, int now, int minCustomers) {
        var doubled = now >= 2 * then && now - then >= 3;
        var crossed = then < minCustomers && now >= minCustomers;
        return now > then && (doubled || crossed);
    }
}
