package com.isc.edrak.manufacturing;

import com.isc.edrak.capabilitygap.CapabilityGap;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Who should close a declared capability gap, as EdrakQi suggests it (ADR-093). A suggestion only: accepting a gap
 * stays a person's act through the ordinary "Own it" (ADR-086), and the form is pre-filled with this.
 *
 * <p>Read from the capability's own words and the step's action (its id, drafted from the pattern's verb and object:
 * {@code announce_surplus}, {@code refund_fee}); the journey's longer sentence for what is missing is read only when
 * those say nothing. A word counts whole or with its endings, so "holder" is never "hold" (the first cut of 31 October
 * 2026 read "the surplus holder announces" as money changing hands):
 * <ul>
 *   <li>money changing hands (pay, hold, release, refund, settle) — ISC builds it, PLATFORM owns it: a money flow is
 *       a capability every experience reuses. Read only from the capability and its step, never the sentence;</li>
 *   <li>identity, verification, traceability, the law — ISC builds it, COMPLIANCE owns it;</li>
 *   <li>a pickup, a courier, a partner's hands — ISC acquires it, MERCHANT_OPERATIONS owns it;</li>
 *   <li>what a person sees and presses in this experience (announce, list, match, notify, claim, photograph) — the
 *       builder builds it in the app it delivers, PRODUCT owns it at ISC;</li>
 *   <li>anything else — ISC builds it, owned by the experience's own function, else ENGINEERING.</li>
 * </ul>
 */
final class GapRoutes {

    record Suggestion(CapabilityGap.Route route, String ownerFunction, String why) {

        Map<String, Object> asMap() {
            var out = new LinkedHashMap<String, Object>();
            out.put("route", route.name());
            out.put("ownerFunction", ownerFunction);
            out.put("why", why);
            return out;
        }
    }

    private static final List<String> MONEY = List.of("pay", "paid", "hold", "held", "release", "refund", "settle",
            "money", "wallet", "charge", "price", "deposit", "escrow", "fee", "payment", "billing");
    private static final List<String> COMPLIANCE = List.of("identity", "verif", "kyc", "trace", "law", "legal",
            "licen", "consent", "audit", "safety", "complian", "hygien");
    private static final List<String> HANDS = List.of("pickup", "pick", "collect", "courier", "deliver", "dispatch",
            "driver", "partner", "volunteer", "transport", "logistic");
    private static final List<String> SCREEN = List.of("announce", "list", "match", "notif", "reserve", "browse",
            "offer", "accept", "order", "confirm", "show", "lock", "claim", "assign", "tell", "photo", "evidence");
    /** The endings a money word may carry and still be that word: "refunds", "settled", "paying" — not "holder". */
    private static final List<String> ENDINGS = List.of("", "s", "es", "ed", "ing", "ment", "ments");

    private GapRoutes() {
    }

    static Suggestion suggest(CapabilityGap gap, String experienceOwnerFunction) {
        var own = words(nz(gap.getCapabilityRef()) + " " + nz(gap.getStepKey()));
        var said = words(nz(gap.getMissing()));
        if (own.stream().anyMatch(GapRoutes::money)) {
            return new Suggestion(CapabilityGap.Route.ISC_BUILDS, "PLATFORM",
                    "money changes hands at this step: a flow every experience reuses, built once by ISC");
        }
        var fit = route(own);
        if (fit == null) {
            fit = route(said);
        }
        if (fit != null) {
            return fit;
        }
        var owner = experienceOwnerFunction == null || experienceOwnerFunction.isBlank() ? "ENGINEERING"
                : experienceOwnerFunction.strip().toUpperCase(Locale.ROOT);
        return new Suggestion(CapabilityGap.Route.ISC_BUILDS, owner,
                "nothing in its words names who else would: ISC builds it, owned by the experience's function");
    }

    /** Identity or the law, then someone's hands, then the screen; null when the words name none. */
    private static Suggestion route(List<String> words) {
        if (any(words, COMPLIANCE)) {
            return new Suggestion(CapabilityGap.Route.ISC_BUILDS, "COMPLIANCE",
                    "identity, traceability or the law is at stake: ISC answers for it");
        }
        if (any(words, HANDS)) {
            return new Suggestion(CapabilityGap.Route.ISC_ACQUIRES, "MERCHANT_OPERATIONS",
                    "someone's hands do this step: a partner ISC brings in");
        }
        if (any(words, SCREEN)) {
            return new Suggestion(CapabilityGap.Route.BUILDER_BUILDS, "PRODUCT",
                    "what a person sees and presses in this experience: built in the app the builder delivers");
        }
        return null;
    }

    /** A money word whole, or with one of its endings. */
    private static boolean money(String word) {
        return MONEY.stream().anyMatch(m -> word.startsWith(m) && ENDINGS.contains(word.substring(m.length())));
    }

    private static List<String> words(String text) {
        return List.of(text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+"));
    }

    private static boolean any(List<String> words, List<String> of) {
        return words.stream().anyMatch(w -> !w.isEmpty() && of.stream().anyMatch(w::startsWith));
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
