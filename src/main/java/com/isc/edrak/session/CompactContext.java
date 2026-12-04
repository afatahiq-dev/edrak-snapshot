package com.isc.edrak.session;

import com.isc.edrak.session.context.DomainContextService.DomainContextPackage;
import com.isc.edrak.session.context.DomainContextService.Item;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The area context as ARP-001 v1.2 hands it to an agent (ADR-094): what the conversation's topic needs, not the
 * area's catalogue.
 *
 * <p>Measured on production, 14 days to 31 October 2026: an open answered Labeeb with 25 KB on average, 12 KB of it
 * the title of every confirmed knowledge item in the area, every time. Under v1.2 each area carries at most
 * {@link #KNOWLEDGE_PER_DOMAIN} of them, ranked by the words they share with what the conversation is about (its
 * topic, else its stated intent), then by authority, newest version first; {@code confirmedKnowledgeTotal} says how
 * many the area holds, and {@code edrak.recall} reaches the rest. Everything else in the package is as v1.1 has it.
 */
public final class CompactContext {

    /** At most this many confirmed knowledge items per area under v1.2. */
    public static final int KNOWLEDGE_PER_DOMAIN = 10;

    private CompactContext() {
    }

    public static List<Map<String, Object>> domains(List<DomainContextPackage> packages, String about) {
        var words = words(about);
        var out = new ArrayList<Map<String, Object>>();
        for (var p : packages) {
            var m = new LinkedHashMap<String, Object>();
            m.put("domain", p.domain());
            m.put("domainState", p.domainState());
            m.put("confirmationAuthorities", p.confirmationAuthorities());
            m.put("confirmedKnowledge", ranked(p.confirmedKnowledge(), words));
            m.put("confirmedKnowledgeTotal", p.confirmedKnowledge().size());
            if (p.confirmedKnowledge().size() > KNOWLEDGE_PER_DOMAIN) {
                m.put("moreKnowledge", "edrak.recall finds the rest of this area's confirmed knowledge");
            }
            m.put("relevantExperience", p.relevantExperience());
            m.put("confirmedExperienceCount", p.confirmedExperienceCount());
            m.put("activePolicies", p.activePolicies());
            m.put("activeDecisions", p.activeDecisions());
            m.put("unresolvedContradictions", p.unresolvedContradictions());
            m.put("knownGaps", p.knownGaps());
            m.put("availableCapabilityClasses", p.availableCapabilityClasses());
            m.put("proposalsAwaitingDecision", p.proposalsAwaitingDecision());
            m.put("freshness", p.freshness());
            m.put("helixSuggestions", p.helixSuggestions());
            out.add(m);
        }
        return out;
    }

    /** The items sharing most words with {@code about}, then the most authoritative, then the newest; capped. */
    static List<Item> ranked(List<Item> items, Set<String> about) {
        return items.stream()
                .sorted(Comparator.comparingInt((Item i) -> -shared(words(i.title()), about))
                        .thenComparing(i -> -(i.authorityLevel() == null ? 0 : i.authorityLevel()))
                        .thenComparing(i -> -(i.version() == null ? 0 : i.version()))
                        .thenComparing(Item::id))
                .limit(KNOWLEDGE_PER_DOMAIN)
                .toList();
    }

    private static int shared(Set<String> a, Set<String> b) {
        var n = 0;
        for (var w : a) {
            if (b.contains(w)) {
                n++;
            }
        }
        return n;
    }

    /** The words of a text worth matching: letters of any script, three or more, lower-cased. */
    static Set<String> words(String text) {
        var out = new HashSet<String>();
        if (text == null) {
            return out;
        }
        for (var w : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (w.length() >= 3) {
                out.add(w);
            }
        }
        return out;
    }
}
