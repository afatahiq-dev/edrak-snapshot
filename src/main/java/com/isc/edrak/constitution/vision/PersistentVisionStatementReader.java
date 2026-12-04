package com.isc.edrak.constitution.vision;

import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.constitution.ConstitutionVersion;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Higher management's vision read from canonical memory (ADR-068, V086): the CONFIRMED principles of the
 * {@code vision} scope whose areas include {@code *} or any of the given domain codes. A proposed or rejected vision
 * statement is never returned, and neither is a principle of any other constitution.
 *
 * <p>A vision statement is proposed through {@code POST /api/v1/constitution} with {@code scope: "vision"}: its
 * {@code title} names it, its {@code interpretation} is the statement as management wrote it (returned as
 * {@link VisionStatement#statement()}), its {@code normativeTest} is required, and {@code areas} defaults to
 * {@code ["*"]}, and {@code expects.facets} names the facets its addressing evidence must carry (V108), returned as
 * {@link VisionStatement#expectsFacets()}.
 */
@Service
public class PersistentVisionStatementReader implements VisionStatementReader {

    private final ConstitutionService constitution;

    public PersistentVisionStatementReader(ConstitutionService constitution) {
        this.constitution = constitution;
    }

    @Override
    @Transactional(readOnly = true)
    public List<VisionStatement> confirmedApplyingTo(Collection<String> domainCodes) {
        Set<String> wanted = domainCodes == null ? Set.of() : domainCodes.stream()
                .filter(Objects::nonNull)
                .map(code -> code.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        return constitution.confirmedPrinciplesInScope(ConstitutionService.SCOPE_VISION).stream()
                .filter(version -> applies(version, wanted))
                .map(version -> new VisionStatement(version.getPrinciple().getCode(), (int) version.getVersion(),
                        version.getInterpretation(), version.getNormativeTest(), List.copyOf(version.getAppliesTo()),
                        version.getClassification(), List.copyOf(version.getExpectsFacets())))
                .toList();
    }

    private static boolean applies(ConstitutionVersion version, Set<String> wanted) {
        var areas = version.getAppliesTo();
        return areas.contains(ConstitutionVersion.ALL_AREAS) || areas.stream().anyMatch(wanted::contains);
    }
}
