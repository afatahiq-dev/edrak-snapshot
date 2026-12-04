package com.isc.edrak.pain;

import java.util.List;

/**
 * What a merge did (ISC Ontology v1 §5): {@code from} was archived into
 * {@code into}; each of its live edges was either re-pointed (archived and
 * re-written against {@code into}: old → new public ids) or only archived,
 * because {@code into} already held a live edge of that type to that
 * experience.
 *
 * @param fromPublicId  the pain that disappeared
 * @param intoPublicId  the pain that survives
 * @param repointed     pairs of {@code PREL-} ids, archived edge → its replacement
 * @param archivedOnly  {@code PREL-} ids archived without a replacement
 */
public record PainMerge(String fromPublicId, String intoPublicId,
                        List<Repointed> repointed, List<String> archivedOnly) {

    public record Repointed(String from, String to) {
    }

    public PainMerge {
        repointed = repointed == null ? List.of() : List.copyOf(repointed);
        archivedOnly = archivedOnly == null ? List.of() : List.copyOf(archivedOnly);
    }
}
