package com.isc.edrak.aspectauthority;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * The authority map read from canonical memory (ADR-068, V086): the single CONFIRMED version, and nothing else. A
 * proposed map, the seeded draft included, names no authority.
 *
 * <p>{@link AspectAuthority#capabilityClass()} is {@code null} for an entry whose facet no capability class approves
 * (in the owner's draft, {@code boundaries}): that facet is people's only, and the fallback function approves it.
 */
@Service
public class PersistentAspectAuthorityMap implements AspectAuthorityMap {

    private final AspectAuthorityMapVersionRepository versions;

    public PersistentAspectAuthorityMap(AspectAuthorityMapVersionRepository versions) {
        this.versions = versions;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AspectAuthority> forFacet(String facetCode) {
        if (facetCode == null) {
            return Optional.empty();
        }
        var code = facetCode.trim().toLowerCase(java.util.Locale.ROOT);
        return entries().stream().filter(entry -> entry.facetCode().equals(code)).findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public List<AspectAuthority> entries() {
        return versions.findFirstByState(AspectAuthorityMapState.CONFIRMED)
                .map(version -> version.getEntries().stream()
                        .map(entry -> new AspectAuthority(entry.getFacetCode(), entry.getCapabilityClass(),
                                entry.getFallbackFunction(), version.ref()))
                        .toList())
                .orElse(List.of());
    }
}
