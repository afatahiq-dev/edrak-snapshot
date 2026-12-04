package com.isc.edrak.constitution;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Which version of each principle is in force (ADR-095 ruling 2, approved by the owner 2 November 2026).
 *
 * <p>Confirmed and in force used to be the same thing. They are not since the owner's amendments are enacted with a
 * notice: a version the owner confirms takes effect on its {@code effective_from}, seven days later by default, and
 * until then the version it replaces still governs. Confirming still supersedes the previous version at once, as it
 * always has (its {@code effective_to} is the day before the new one takes effect), so the record says what was
 * decided the day it was decided. What governs is read here, and only here.
 *
 * <p>The rule, for one principle on a date: its CONFIRMED version, if its {@code effective_from} is empty or not after
 * the date; otherwise — the confirmed version is in its notice — the highest SUPERSEDED version below it that had
 * begun by the date. A principle with no CONFIRMED version has nothing in force: a superseded version never comes back
 * on its own.
 *
 * <p>Every reader that acts on "the confirmed principle" reads through this: the critic, recall, the constitutional
 * gate, the vision statements, EOC-001's text and hash, the console's chat, Article 11's exception
 * ({@code AdvisorDisclosure}) and the constitution API. The projections (graph, semantic index) and the provenance
 * tracer keep the record's CONFIRMED version: they describe what was decided, not what governs today.
 */
@Component
public class ConstitutionInForce {

    private final ConstitutionVersionRepository versions;
    private final Clock clock;

    public ConstitutionInForce(ConstitutionVersionRepository versions, Clock clock) {
        this.versions = versions;
        this.clock = clock;
    }

    /** Today, as every in-force question is asked: the UTC date, as confirmations are dated. */
    public LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    /** The principles of one constitution in force today, in code order. */
    @Transactional(readOnly = true)
    public List<ConstitutionVersion> inScope(String scope) {
        return inScope(scope, today());
    }

    /** The principles of one constitution in force on {@code on}, in code order. */
    @Transactional(readOnly = true)
    public List<ConstitutionVersion> inScope(String scope, LocalDate on) {
        return select(versions.findStandingInScope(scope, on), on);
    }

    /** The ISC Experience Constitution's principles named by {@code codes} that are in force today, in code order. */
    @Transactional(readOnly = true)
    public List<ConstitutionVersion> experienceByCodes(Collection<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        var on = today();
        return select(versions.findStandingByCodes(ConstitutionService.SCOPE_EXPERIENCE, List.copyOf(codes), on), on);
    }

    /** The version of the principle {@code code} (any constitution) in force today. */
    @Transactional(readOnly = true)
    public Optional<ConstitutionVersion> ofCode(String code) {
        return ofCode(code, today());
    }

    /** The version of the principle {@code code} (any constitution) in force on {@code on}. */
    @Transactional(readOnly = true)
    public Optional<ConstitutionVersion> ofCode(String code, LocalDate on) {
        return select(versions.findStandingByCode(code, on), on).stream().findFirst();
    }

    /**
     * Of the CONFIRMED and SUPERSEDED versions given (any principles), the one in force for each principle on
     * {@code on}, in principle-code order. Pure; the rule is the class comment's.
     */
    public static List<ConstitutionVersion> select(Collection<ConstitutionVersion> standing, LocalDate on) {
        var byPrinciple = new LinkedHashMap<UUID, List<ConstitutionVersion>>();
        for (var v : standing) {
            byPrinciple.computeIfAbsent(v.getPrinciple().getId(), k -> new java.util.ArrayList<>()).add(v);
        }
        return byPrinciple.values().stream()
                .map(onePrinciple -> inForce(onePrinciple, on))
                .flatMap(Optional::stream)
                .sorted(Comparator.comparing((ConstitutionVersion v) -> v.getPrinciple().getCode()))
                .toList();
    }

    /** The version of one principle in force on {@code on}, of its versions given. */
    static Optional<ConstitutionVersion> inForce(Collection<ConstitutionVersion> onePrinciple, LocalDate on) {
        var confirmed = onePrinciple.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst();
        if (confirmed.isEmpty()) {
            return Optional.empty();
        }
        if (begun(confirmed.get(), on)) {
            return confirmed;
        }
        // In its notice: the version it superseded governs until it takes effect.
        var pending = confirmed.get().getVersion();
        return onePrinciple.stream()
                .filter(v -> v.getState() == LifecycleState.SUPERSEDED)
                .filter(v -> v.getVersion() < pending)
                .filter(v -> begun(v, on))
                .max(Comparator.comparingLong(ConstitutionVersion::getVersion));
    }

    private static boolean begun(ConstitutionVersion v, LocalDate on) {
        return v.getEffectiveFrom() == null || !v.getEffectiveFrom().isAfter(on);
    }
}
