package com.isc.edrak.composition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Where, in a journey, each pain of a cluster is removed (ADR-107, A). The one judgement in a composition that is not
 * read from the record: the record says which pains and which steps there are, not which step answers which pain.
 *
 * <p>Whatever answers it is held to the record: a step id or a pain reference that was not offered is dropped, a
 * placement without its mechanism ({@code how}) is dropped, and a pain left out is listed by the composition as not
 * removed. Helix weighs the placements with the design (stage 4); they are the design's intention, never the pain
 * measured removed.
 */
public interface PainPlacement {

    /** A step as the placement sees it. */
    record StepView(String id, String actor, String label, List<String> produces) {
    }

    /** A pain as the placement sees it. */
    record PainView(String ref, String statement, String feltBy) {
    }

    /** One step, the pains it removes, and how. */
    record Placed(String step, List<String> pains, String how) {
    }

    /**
     * The pains placed on the steps, or an empty list when nothing can place them now (no model configured, or it
     * did not answer). Never throws for an unavailable model.
     */
    List<Placed> place(String experienceName, List<StepView> steps, List<PainView> pains);

    /**
     * The same, told how sensitive the pains are, so a placement that sends them somewhere can hold them to that
     * place's ceiling (F-014). One that sends them nowhere places them as {@link #place} does.
     */
    default List<Placed> place(String experienceName, List<StepView> steps, List<PainView> pains,
                               com.isc.edrak.common.Classification classification) {
        return place(experienceName, steps, pains);
    }

    /** Whether anything stands behind {@link #place}; the composition says so when nothing does. */
    boolean available();

    /**
     * What is kept of an answer: steps and pains that were offered, a mechanism on each, and each pain on one step
     * only (the first that names it). The same rule whoever answers, so the composer applies it to every answer.
     */
    static List<Placed> held(List<Placed> answer, List<StepView> steps, List<PainView> pains) {
        Set<String> stepIds = new LinkedHashSet<>();
        steps.forEach(s -> stepIds.add(s.id()));
        Set<String> painRefs = new LinkedHashSet<>();
        pains.forEach(p -> painRefs.add(p.ref()));
        var placed = new LinkedHashSet<String>();
        Map<String, Placed> byStep = new LinkedHashMap<>();
        for (var p : answer) {
            if (p == null || p.step() == null || !stepIds.contains(p.step()) || p.how() == null || p.how().isBlank()) {
                continue;
            }
            var mine = new ArrayList<String>();
            for (var ref : p.pains() == null ? List.<String>of() : p.pains()) {
                var r = ref == null ? "" : ref.strip().toUpperCase(java.util.Locale.ROOT);
                if (painRefs.contains(r) && placed.add(r)) {
                    mine.add(r);
                }
            }
            if (mine.isEmpty()) {
                continue;
            }
            var before = byStep.get(p.step());
            if (before == null) {
                byStep.put(p.step(), new Placed(p.step(), mine, p.how().strip()));
            } else {
                var merged = new ArrayList<>(before.pains());
                merged.addAll(mine);
                byStep.put(p.step(), new Placed(p.step(), merged, before.how()));
            }
        }
        return List.copyOf(byStep.values());
    }
}
