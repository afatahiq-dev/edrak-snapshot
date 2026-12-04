package com.isc.edrak.pain;

import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * Where a merged pain now lives, for one caller (ISC Ontology v1 §5).
 *
 * <p>Merges chain: X merged into Y, later Y into Z, sends a reader of X to Z.
 * The survivor may be more sensitive than the pain merged into it (a merge
 * never goes the other way), so its public id is told only to a caller who
 * may read it; anyone else learns only that the pain was merged.
 *
 * <p>Outside {@link PainRegister} because that contract is fixed and this is
 * the REST layer's {@code mergedInto}, not an act or an audited read.
 */
@Component
public class PainSurvivors {

    private final PainRepository pains;
    private final PainVersionRepository versions;

    public PainSurvivors(PainRepository pains, PainVersionRepository versions) {
        this.pains = pains;
        this.versions = versions;
    }

    /** The final survivor's public id when the caller may read it; empty otherwise or when never merged. */
    @Transactional(readOnly = true)
    public Optional<String> visibleSurvivorOf(String painRef, CallerIdentity caller) {
        return pains.findByPublicId(painRef)
                .filter(Pain::isMerged)
                .map(PersistentPainRegister::finalSurvivor)
                .filter(survivor -> PersistentPainRegister.visibleAmong(
                        versions.findByPainIdOrderByVersionDesc(survivor.getId()), caller))
                .map(Pain::getPublicId);
    }
}
