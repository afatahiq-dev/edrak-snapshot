package com.isc.edrak.authorityshadow;

import com.isc.edrak.aspectauthority.AspectAuthorityMap;
import com.isc.edrak.aspectauthority.AuthorityMapPerspectives;
import com.isc.edrak.aspectauthority.CapabilityClassBindings;
import com.isc.edrak.manufacturing.AreaExperts;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Who the authority map, version 2, would name (ADR-095 §4, §5 Phase 2), read from canonical memory.
 *
 * <p><strong>Shadow only.</strong> Nothing that allows or refuses a decision may read this: the shadow comparison asks
 * it after a decision has committed, and records the answer next to who decided. Its answers name no one with any
 * authority, and it writes nothing.
 *
 * <p>The map it reads is the single CONFIRMED version, and only if that version carries knowledge perspectives
 * ({@code authority_map_knowledge_entry}, V144): a confirmed version 1, which has none, is not a version 2 and the
 * shadow answers empty. With {@code edrak.authority-shadow.read-proposed} it reads the newest PROPOSED version with
 * knowledge perspectives instead, when no confirmed one has them (EdrakDev, before the owner confirms).
 *
 * <p>Two kinds of perspective:
 *
 * <ul>
 *   <li>A <em>facet</em> (an item with a facet code: a facet's evidence). Decision authority (ADR-068's entry): the
 *       capability class, which holds it only once a capability of the class has a CONFIRMED binding — until then the
 *       fallback function decides and the answer is marked fell back. A facet with no class is kept with people: the
 *       fallback function holds it.</li>
 *   <li>A <em>knowledge kind</em> (knowledge, pains, broken experiences, components, personas, the facts of
 *       {@code principle:}/{@code vision:} evidence, customer value). Knowledge authority: the people named expert for
 *       the item's areas; while none is, the functions holding a live KNOWLEDGE CONFIRM grant over the areas, and
 *       while none does, those holding one over {@code *} (today the owner's temporary fallback, V142).</li>
 * </ul>
 *
 * <p>{@code AREA}, as a fallback, is resolved the same way for both. A decision is mandatory (ADR-095 §6.4) when its
 * facet is, or when any of its areas is one of the map's mandatory areas.
 *
 * <p>Not covered, so empty: the constitution ({@code PRINCIPLE_VERSION}: constitutional authority, not delegated by
 * the map), decision records, assemblies, the map itself, and every other object type without a knowledge kind.
 */
@Service
public class PersistentShadowAuthority implements ShadowAuthority {

    public static final String FORM_KNOWLEDGE = "KNOWLEDGE";
    public static final String FORM_DECISION = "DECISION";
    public static final String APPROVED = "APPROVED";

    /** The knowledge kind for "the experience answers a core pain" (ruling 7). */
    public static final String CUSTOMER_VALUE = "CUSTOMER_VALUE";
    /** The knowledge kind for the facts of {@code principle:}/{@code vision:} evidence. */
    public static final String EVIDENCE_FACT = "EVIDENCE_FACT";

    /** A validation record's object type, and the knowledge kind it is decided from. */
    private static final Map<String, String> KIND_OF = Map.of(
            "KNOWLEDGE_VERSION", "KNOWLEDGE",
            "PAIN_VERSION", "PAIN",
            "PAIN_RELATIONSHIP", "PAIN",
            "EXPERIENCE_VERSION", "EXPERIENCE",
            "COMPONENT_VERSION", "COMPONENT",
            "COMPONENT_COMPOSITION", "COMPONENT",
            "PERSONA_VERSION", "PERSONA");

    private static final String WILDCARD = "*";

    /** The map version read, its facets, its knowledge perspectives and its mandatory areas. */
    private record MapRead(UUID versionId, String ref, Map<String, Facet> facets,
                           Map<String, AuthorityMapPerspectives.KnowledgeEntry> kinds, Set<String> mandatoryAreas) {
    }

    private record Facet(String facetCode, String capabilityClass, String fallbackFunction, boolean mandatory) {
    }

    private record Grant(String functionCode, String domainCode) {
    }

    private final JdbcTemplate jdbc;
    private final AuthorityMapPerspectives perspectives;
    private final AreaExperts experts;
    private final CapabilityClassBindings bindings;
    private final AuthorityShadowProperties properties;
    private final Clock clock;

    public PersistentShadowAuthority(JdbcTemplate jdbc, AuthorityMapPerspectives perspectives, AreaExperts experts,
                                     CapabilityClassBindings bindings, AuthorityShadowProperties properties,
                                     Clock clock) {
        this.jdbc = jdbc;
        this.perspectives = perspectives;
        this.experts = experts;
        this.bindings = bindings;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Expected> wouldDecide(Item item) {
        if (item == null) {
            return Optional.empty();
        }
        var map = read();
        if (map.isEmpty()) {
            return Optional.empty();
        }
        var areas = areas(item.areaCodes());
        if (item.facetCode() != null && !item.facetCode().isBlank()) {
            var facet = map.get().facets().get(item.facetCode().trim().toLowerCase(Locale.ROOT));
            return facet == null ? Optional.empty() : Optional.of(decision(map.get(), facet, areas));
        }
        var kind = kindOf(item.objectType());
        return kind.flatMap(k -> knowledge(map.get(), k, areas));
    }

    /**
     * Who map v2 would name for a knowledge kind directly, without an object type: the way to ask about the two kinds
     * no validation record's object type carries, {@link #CUSTOMER_VALUE} and {@link #EVIDENCE_FACT}. Empty when no
     * v2 map is readable, the shadow is off, or the map has no entry for the kind.
     *
     * @param objectKind {@code KNOWLEDGE}, {@code PAIN}, {@code EXPERIENCE}, {@code COMPONENT}, {@code PERSONA},
     *                   {@code EVIDENCE_FACT} or {@code CUSTOMER_VALUE}
     * @param areaCodes  the item's areas (domain codes); empty or null when it has none
     */
    @Transactional(readOnly = true)
    public Optional<Expected> wouldDecideKind(String objectKind, List<String> areaCodes) {
        if (objectKind == null || objectKind.isBlank()) {
            return Optional.empty();
        }
        return read().flatMap(map -> knowledge(map, objectKind.trim().toUpperCase(Locale.ROOT), areas(areaCodes)));
    }

    /**
     * Who map v2 would name to judge an experience's customer value — whether it answers a core pain (ADR-095 §4).
     * Rests on ruling 7, which Architecture has not approved: the answer's {@code rulingStatus} is
     * {@code PROPOSED_RULING} while the map says so.
     *
     * @param areaCodes the experience's areas
     */
    @Transactional(readOnly = true)
    public Optional<Expected> customerValue(List<String> areaCodes) {
        return wouldDecideKind(CUSTOMER_VALUE, areaCodes);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> mapRef() {
        return read().map(MapRead::ref);
    }

    /** The knowledge kind a validation record's object type is decided from; empty when the shadow does not cover it. */
    public static Optional<String> kindOf(String objectType) {
        return objectType == null ? Optional.empty()
                : Optional.ofNullable(KIND_OF.get(objectType.trim().toUpperCase(Locale.ROOT)));
    }

    // ---- the perspectives -------------------------------------------------------------------------------------------

    private Expected decision(MapRead map, Facet facet, List<String> areas) {
        var fallback = resolve(facet.fallbackFunction(), areas);
        var mandatory = facet.mandatory() || anyMandatory(map, areas);
        if (facet.capabilityClass() == null) {
            // Kept with people: the fallback function is the holder, not a stand-in for one.
            return new Expected(map.ref(), facet.facetCode(), FORM_DECISION, HolderKind.FUNCTION, fallback, fallback,
                    false, mandatory, APPROVED, null);
        }
        var bound = !bindings.confirmedMembersOf(facet.capabilityClass()).isEmpty();
        return new Expected(map.ref(), facet.facetCode(), FORM_DECISION, HolderKind.CAPABILITY_CLASS,
                List.of(facet.capabilityClass()), fallback, !bound, mandatory, APPROVED, null);
    }

    private Optional<Expected> knowledge(MapRead map, String kind, List<String> areas) {
        var entry = map.kinds().get(kind);
        if (entry == null) {
            return Optional.empty();
        }
        var holders = experts.of(areas).stream().map(AreaExperts.AreaExpert::personSub).distinct().toList();
        var fallback = resolve(entry.fallbackFunction(), areas);
        return Optional.of(new Expected(map.ref(), kind, FORM_KNOWLEDGE, HolderKind.AREA_EXPERT, holders, fallback,
                holders.isEmpty(), anyMandatory(map, areas), entry.rulingStatus(), entry.rulingRef()));
    }

    private static boolean anyMandatory(MapRead map, List<String> areas) {
        return areas.stream().anyMatch(area -> map.mandatoryAreas().contains(area.toLowerCase(Locale.ROOT)));
    }

    /**
     * A fallback as the functions it names. {@code AREA}: the functions whose live KNOWLEDGE CONFIRM grants name every
     * one of the areas; when none does (or the item has no area), those holding one over {@code *}. A function code
     * names itself.
     */
    private List<String> resolve(String fallbackFunction, List<String> areas) {
        if (!AspectAuthorityMap.AspectAuthority.AREA.equals(fallbackFunction)) {
            return List.of(fallbackFunction);
        }
        var grants = liveKnowledgeConfirmGrants();
        var byFunction = grants.stream().filter(grant -> !WILDCARD.equals(grant.domainCode()))
                .collect(Collectors.groupingBy(Grant::functionCode,
                        Collectors.mapping(grant -> grant.domainCode().toLowerCase(Locale.ROOT), Collectors.toSet())));
        var named = new TreeSet<String>();
        if (!areas.isEmpty()) {
            byFunction.forEach((function, domains) -> {
                if (areas.stream().allMatch(area -> domains.contains(area.toLowerCase(Locale.ROOT)))) {
                    named.add(function);
                }
            });
        }
        if (!named.isEmpty()) {
            return List.copyOf(named);
        }
        return grants.stream().filter(grant -> WILDCARD.equals(grant.domainCode())).map(Grant::functionCode)
                .collect(Collectors.toCollection(TreeSet::new)).stream().toList();
    }

    private List<Grant> liveKnowledgeConfirmGrants() {
        var today = Date.valueOf(LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC));
        return jdbc.query("SELECT function_code, domain_code FROM authority_assignment WHERE revoked_at IS NULL "
                        + "AND kind = 'CONFIRM' AND form = 'KNOWLEDGE' AND effective_from <= ? "
                        + "AND (effective_to IS NULL OR effective_to >= ?)",
                (rs, i) -> new Grant(rs.getString("function_code"), rs.getString("domain_code")), today, today);
    }

    // ---- the map ----------------------------------------------------------------------------------------------------

    private Optional<MapRead> read() {
        if (!properties.enabled()) {
            return Optional.empty();
        }
        var version = version("v.state = 'CONFIRMED'");
        if (version.isEmpty() && properties.readProposed()) {
            version = version("v.state = 'PROPOSED'");
        }
        return version.map(this::load);
    }

    /** The newest version in this state carrying knowledge perspectives: id and ref. */
    private Optional<Map.Entry<UUID, String>> version(String state) {
        return jdbc.query("SELECT v.id, m.public_id, v.version FROM aspect_authority_map_version v "
                        + "JOIN aspect_authority_map m ON m.id = v.map_id WHERE " + state
                        + " AND EXISTS (SELECT 1 FROM authority_map_knowledge_entry k WHERE k.version_id = v.id) "
                        + "ORDER BY v.proposed_at DESC, v.version DESC LIMIT 1",
                (rs, i) -> Map.entry(rs.getObject("id", UUID.class),
                        rs.getString("public_id") + " v" + rs.getLong("version")))
                .stream().findFirst();
    }

    private MapRead load(Map.Entry<UUID, String> version) {
        var id = version.getKey();
        var facets = jdbc.query("SELECT facet_code, capability_class, fallback_function, mandatory "
                        + "FROM aspect_authority_entry WHERE version_id = ?",
                (rs, i) -> new Facet(rs.getString("facet_code"), rs.getString("capability_class"),
                        rs.getString("fallback_function"), rs.getBoolean("mandatory")), id)
                .stream().collect(Collectors.toMap(Facet::facetCode, Function.identity()));
        var kinds = perspectives.knowledgeEntries(id).stream()
                .collect(Collectors.toMap(AuthorityMapPerspectives.KnowledgeEntry::objectKind, Function.identity()));
        var mandatory = perspectives.mandatoryAreas(id).stream()
                .map(area -> area.domainCode().toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        return new MapRead(id, version.getValue(), Map.copyOf(facets), Map.copyOf(kinds), Set.copyOf(mandatory));
    }

    private static List<String> areas(Collection<String> areaCodes) {
        if (areaCodes == null) {
            return List.of();
        }
        var out = new LinkedHashSet<String>();
        areaCodes.stream().filter(Objects::nonNull).map(String::strip).filter(code -> !code.isEmpty())
                .forEach(out::add);
        return List.copyOf(out);
    }
}
