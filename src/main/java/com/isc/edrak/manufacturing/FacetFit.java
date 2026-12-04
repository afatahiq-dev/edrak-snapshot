package com.isc.edrak.manufacturing;

import com.isc.edrak.enrichment.EnrichmentKind;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.suggestion.HelixSuggestionView;
import com.isc.edrak.suggestion.SuggestionKind;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Which facet a Helix suggestion already on the record can serve as a draft for (ADR-093), so the engine does not ask
 * Helix again for what it has said.
 *
 * <p>A suggestion Helix filed for a facet carries it ({@code detail.facetCode}: FACETS in a conversation's background,
 * FACET_DRAFT from the engine). A knowledge suggestion from the automatic enrichment carries none, and is placed by
 * what it says: a regulation or a licence is what law binds it; a rating or a complaint is how it learns; a pickup, a
 * volunteer or a partner is who does what by hand. The words are ISC's own reading, in English and Iraqi Arabic, and
 * a placement is only ever a draft in front of the expert, who rejects what does not fit.
 *
 * <p>Never a facet only a transaction pattern covers (money flow, trust, disputes): those are a TXP's to say
 * (ADR-087), and a knowledge suggestion is not offered for them.
 */
final class FacetFit {

    /** The words that place a knowledge suggestion, by facet, in the order a tie is broken. */
    static final Map<String, List<String>> WORDS = new java.util.LinkedHashMap<>();

    static {
        WORDS.put("compliance", List.of("law", "legal", "regulat", "licen", "permit", "safety", "hygien", "liabil",
                "complian", "traceab", "authority", "inspect", "قانون", "ترخيص", "رخصة", "سلامة", "تعليمات", "نظام"));
        WORDS.put("data-consent", List.of("consent", "privacy", "personal data", "personal information", "data ",
                "record of", "records", "retention", "موافقة", "خصوصية", "بيانات"));
        WORDS.put("feedback", List.of("rating", "feedback", "complain", "review", "survey", "vote", "تقييم",
                "شكوى", "ملاحظات"));
        WORDS.put("operations", List.of("pickup", "pick up", "collect", "volunteer", "driver", "courier", "staff",
                "partner", "by hand", "schedule", "announce", "notify", "quantity", "logistic", "support", "استلام",
                "توصيل", "متطوع", "سائق", "إعلان", "اعلان"));
        WORDS.put("boundaries", List.of("first", "priority", "only ", "not ", "exclude", "cancel", "limit", "edge",
                "out of scope", "never", "أولوية", "فقط", "إلغاء", "الغاء"));
        WORDS.put("cost-owners", List.of("cost", "bears", "pays for", "fee", "تكلفة", "كلفة", "يتحمل"));
        WORDS.put("business-model", List.of("revenue", "subscription", "commission", "earn", "business model",
                "sustain", "إيراد", "عمولة", "اشتراك"));
    }

    private FacetFit() {
    }

    /** The facet code a suggestion serves as a draft for, or null when it fits none it may stand for. */
    static String facetOf(HelixSuggestionView s) {
        if (s == null || s.kind() != SuggestionKind.KNOWLEDGE) {
            return null;
        }
        var tagged = s.detail() == null ? null : s.detail().get("facetCode");
        if (tagged != null) {
            var code = String.valueOf(tagged);
            if (EnrichmentKind.DRAFT_OUTCOME_METRIC.equals(code) || EnrichmentKind.DRAFT_PRINCIPLES.equals(code)) {
                return code;
            }
            var facet = ExperienceFacets.byCode(code);
            return facet == null || facet.structural() || ExperienceFacets.PATTERN_ONLY.contains(code) ? null : code;
        }
        var words = (nz(s.text()) + " " + nz(s.detail() == null ? null : s.detail().get("content")))
                .toLowerCase(Locale.ROOT);
        String best = null;
        var most = 0;
        for (var e : WORDS.entrySet()) {
            var n = (int) e.getValue().stream().filter(words::contains).count();
            if (n > most) {
                most = n;
                best = e.getKey();
            }
        }
        return best;
    }

    private static String nz(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
