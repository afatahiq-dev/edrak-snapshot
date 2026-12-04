package com.isc.edrak.governance;

import com.isc.edrak.common.PublicIds;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * That every reference a proposal carries names something on the record, and,
 * when one does not, a refusal that says which field it was and what the id
 * actually is (EOC-001 art. 13).
 *
 * <p>Until 24 October 2026 the transaction and solution registers answered "No
 * service on the record for [TXP-00000034]": the kind the field expects, not
 * the field, and not that the id was a transaction pattern put in the wrong
 * place. Nawaar could not tell from that which of its references to fix. Now a
 * misplaced id is {@code WRONG_KIND_OF_REFERENCE} — "serviceRefs names
 * TXP-00000034, a transaction pattern; serviceRefs takes services (SVC-…)." —
 * and an id of the right kind that is simply not there is
 * {@code UNKNOWN_REFERENCE}; both carry the field.
 */
public final class References {

    private References() {
    }

    /**
     * Refuses unless every one of {@code refs} passes {@code exists}.
     *
     * @param field  the request field, as the caller sent it ({@code serviceRefs})
     * @param kind   what the field takes, singular ({@code service})
     * @param prefix that kind's public-id prefix ({@code SVC})
     * @param remedy what to do besides checking the id ("propose the service first")
     */
    public static void requireKnown(String field, String kind, String prefix, List<String> refs,
                                    Predicate<String> exists, String remedy) {
        var missing = new ArrayList<String>();
        for (var r : refs == null ? List.<String>of() : refs) {
            if (!exists.test(r)) {
                missing.add(r);
            }
        }
        if (!missing.isEmpty()) {
            throw unknown(field, kind, prefix, missing, remedy);
        }
    }

    /**
     * The refusal for {@code missing}: {@code WRONG_KIND_OF_REFERENCE} when any
     * of them is another kind's id, otherwise {@code UNKNOWN_REFERENCE}.
     */
    public static RefusedException unknown(String field, String kind, String prefix, List<String> missing,
                                           String remedy) {
        var takes = "%s takes %ss (%s-…).".formatted(field, kind, prefix);
        for (var r : missing) {
            var actual = PublicIds.kindOf(r);
            if (actual != null && !actual.equals(kind)) {
                return new RefusedException("WRONG_KIND_OF_REFERENCE", 422,
                        "%s names %s, %s %s; %s".formatted(field, r.strip(), article(actual), actual, takes),
                        "Move %s to the field that takes %s %s, or put the %s's own id here. Nothing was recorded."
                                .formatted(r.strip(), article(actual), actual, kind), field);
            }
        }
        return new RefusedException("UNKNOWN_REFERENCE", 422,
                "%s names %s: no %s on the record by that id; a proposal names only what exists. %s"
                        .formatted(field, String.join(", ", missing), kind, takes),
                "Check the id (find it with the recall and get tools), " + remedy
                        + ", or leave the reference out. Nothing was recorded.", field);
    }

    private static String article(String noun) {
        return "aeiou".indexOf(noun.charAt(0)) >= 0 ? "an" : "a";
    }
}
