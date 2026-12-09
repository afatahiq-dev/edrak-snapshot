package com.isc.edrak.aspectauthority;

import com.isc.edrak.access.AgentRoleRegistry;
import com.isc.edrak.capabilitycontext.CapabilityReferenceRepository;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentClass;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Who may decide a knowledge version <em>as a readiness aspect</em> (ADR-068).
 *
 * <p>The owner's rule: the commercial capability confirms the commercial aspect, security the security aspects, risk
 * the risk aspects, the accountants the money. The confirmed authority map names, for each ECD-001 facet, the
 * capability class that approves it and the function that holds the authority when no capability of that class is
 * bound. This service applies that map to one caller, one version, one facet and one experience, and either finds an
 * {@link AspectGrant} or says in a sentence why not.
 *
 * <p>It never loosens the ordinary confirmation. {@code canValidate} still refuses every agent and still asks for
 * the validate scope; this is a second, narrow door that exists only while the switch is on, only for a PROPOSED
 * version filed against exactly one mapped facet of one experience, and only for the authority the confirmed map
 * names. Root authority (the Knowledge Office's wildcard) keeps confirming through the ordinary door, as today.
 *
 * <p>The map and the bindings are read through {@link ObjectProvider}: where no implementation is wired the map is
 * empty and nothing is bound, so the application starts and every aspect act is refused for want of a map entry.
 */
@Service
public class AspectAuthorityService {

    public static final String ACTION_CONFIRM = "ASPECT_CONFIRMED";
    public static final String ACTION_REJECT = "ASPECT_REJECTED";

    /** Why no aspect is decided by its authority while ADR-068 is in dry run (C-15). */
    public static final String DRY_RUN_REFUSAL = "ADR-068 is in dry run: the gate records what it would do and "
            + "nothing else changes, so an aspect is confirmed by a person through the ordinary confirmation, as "
            + "before. Capabilities and fallback functions decide aspects once the dry run is switched off.";

    /** The structural facet a capability may still answer for: what the experience is made of. */
    static final String CAPABILITIES_FACET = "capabilities";

    private final CapabilityAuthorityProperties properties;
    private final ObjectProvider<AspectAuthorityMap> maps;
    private final ObjectProvider<CapabilityClassBindings> bindings;
    private final AgentRoleRegistry roles;
    private final CapabilityReferenceRepository capabilities;
    private final AuthorityService authority;
    private final ExperienceRepository experiences;
    private final ExperienceVersionRepository experienceVersions;
    private final AuditService audit;
    private final JdbcTemplate jdbc;

    public AspectAuthorityService(CapabilityAuthorityProperties properties,
                                  ObjectProvider<AspectAuthorityMap> maps,
                                  ObjectProvider<CapabilityClassBindings> bindings,
                                  AgentRoleRegistry roles,
                                  CapabilityReferenceRepository capabilities,
                                  AuthorityService authority,
                                  ExperienceRepository experiences,
                                  ExperienceVersionRepository experienceVersions,
                                  AuditService audit,
                                  JdbcTemplate jdbc) {
        this.properties = properties;
        this.maps = maps;
        this.bindings = bindings;
        this.roles = roles;
        this.capabilities = capabilities;
        this.authority = authority;
        this.experiences = experiences;
        this.experienceVersions = experienceVersions;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    /** The outcome of asking: a grant, or the sentence that refuses it. */
    public record Decision(AspectGrant grant, String refusal) {
        static Decision refuse(String sentence) {
            return new Decision(null, sentence);
        }

        public boolean allowed() {
            return grant != null;
        }
    }

    /**
     * A version waiting for the authority of one of its aspects.
     *
     * @param owedBy  in words: the capability class and its members, or the fallback function
     * @param owners  for routing: {@code CAPABILITY:<class>} when a capability is bound, else the fallback function;
     *                empty for {@code AREA}, which the caller resolves from the domains
     */
    public record Awaiting(String knowledgePublicId, long version, String title, String facet, List<String> experienceRefs,
                           String capabilityClass, String fallbackFunction, String owedBy, List<String> owners,
                           List<String> domainCodes, java.time.Instant since) {
    }

    public boolean enabled() {
        return properties.on();
    }

    /**
     * Finds the grant or refuses: the refusal is audited (as a denial, in its own transaction) and thrown as
     * {@link NotAuthorizedException} carrying the sentence.
     */
    @Transactional(readOnly = true)
    public AspectGrant authorize(KnowledgeVersion version, String facet, String experienceRef,
                                 CallerIdentity caller, String action) {
        var decision = evaluate(version, facet, experienceRef, caller);
        if (decision.allowed() && ACTION_CONFIRM.equals(action)) {
            decision = retiresOnlyItsOwnFacet(version, decision);
        }
        if (decision.allowed()) {
            return decision.grant();
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", decision.refusal());
        detail.put("facet", String.valueOf(facet));
        detail.put("experience", String.valueOf(experienceRef));
        detail.put("actorType", caller.actorType().name());
        audit.recordDenied(caller, action, AuditService.OBJECT_KNOWLEDGE_VERSION,
                version == null ? null : version.getId(),
                version == null ? null : version.getEntry().getPublicId(),
                version == null ? null : version.getVersion(), detail);
        throw new NotAuthorizedException(decision.refusal());
    }

    /** The rules, without side effects. */
    @Transactional(readOnly = true)
    public Decision evaluate(KnowledgeVersion version, String facetCode, String experienceRef, CallerIdentity caller) {
        if (!properties.on()) {
            return Decision.refuse("ADR-068 is not enabled: an aspect is confirmed by a person through the "
                    + "ordinary confirmation, as before.");
        }
        // C-15 (ADR-068 rollout step 2): in dry run the gate records what it would do, and nothing else changes —
        // people keep acting as today. No capability and no fallback function gains an approval until it is off.
        if (properties.dryRun()) {
            return Decision.refuse(DRY_RUN_REFUSAL);
        }
        if (caller == null) {
            return Decision.refuse("An aspect is decided by an authenticated caller.");
        }
        var facet = facetCode == null ? null : ExperienceFacets.byCode(facetCode.trim());
        if (facet == null) {
            return Decision.refuse("'" + facetCode + "' is not a facet of ECD-001.");
        }
        if (facet.structural() && !CAPABILITIES_FACET.equals(facet.code())) {
            return Decision.refuse("The " + facet.code() + " facet is read from the record's own fields, not from "
                    + "knowledge filed against it, so no authority confirms it as an aspect.");
        }
        if (version == null || !caller.mayRead(version.getClassification())) {
            return Decision.refuse("That version is not a proposal you may decide as an aspect.");
        }
        var label = version.getEntry().getPublicId() + " v" + version.getVersion();
        if (version.getState() != LifecycleState.PROPOSED) {
            return Decision.refuse(label + " is " + version.getState().name()
                    + "; only a PROPOSED version is decided as an aspect.");
        }
        var facetTags = facetTagsOf(version);
        if (!facetTags.contains(facet.code())) {
            return Decision.refuse(label + " is not filed against the " + facet.code() + " facet (facet:"
                    + facet.code() + ").");
        }
        if (facetTags.size() > 1) {
            return Decision.refuse(label + " is filed against several facets (" + String.join(", ", facetTags)
                    + "); an aspect authority decides one aspect, so it is decided through the ordinary "
                    + "confirmation, or re-filed against one facet.");
        }
        var constitutional = constitutionalTagsOf(version);
        if (!constitutional.isEmpty()) {
            return Decision.refuse(label + " carries " + String.join(", ", constitutional) + ": it is evidence for "
                    + "the constitutional gate, EdrakQi's most critical check, and such evidence is decided by a person "
                    + "through the ordinary confirmation, never as an aspect.");
        }
        if (experienceRef == null || experienceRef.isBlank()) {
            return Decision.refuse("Name the experience whose " + facet.code() + " aspect this is.");
        }
        var experience = experiences.findByPublicId(experienceRef.trim()).orElse(null);
        if (experience == null) {
            return Decision.refuse("No experience " + experienceRef + " is on the record.");
        }
        var ref = experience.getPublicId();
        var live = liveVersions(experience.getId());
        var experienceClassification = classificationOf(experience.getId(), live);
        if (!caller.mayRead(experienceClassification)) {
            return Decision.refuse("That version is not a proposal you may decide as an aspect.");
        }
        String boundBy;
        if (concepts(version).contains(ExperienceFacets.EXPERIENCE_TAG_PREFIX + ref)) {
            boundBy = AspectGrant.BOUND_BY_TAG;
        } else if (live.stream().anyMatch(v -> v.getKnowledgeRefs() != null
                && v.getKnowledgeRefs().contains(version.getEntry().getPublicId()))) {
            boundBy = AspectGrant.BOUND_BY_CITED;
        } else {
            return Decision.refuse(label + " is not bound to " + ref + ": it neither carries experience:" + ref
                    + " nor is cited by the experience.");
        }
        var entry = map().forFacet(facet.code()).orElse(null);
        if (entry == null) {
            return Decision.refuse("The confirmed authority map names no authority for the " + facet.code()
                    + " aspect; it is confirmed through the ordinary confirmation.");
        }
        var capabilityClass = blankToNull(entry.capabilityClass());
        var members = capabilityClass == null ? List.<String>of() : bindings().confirmedMembersOf(capabilityClass);

        if (caller.isAgent()) {
            return capabilityPath(version, label, facet.code(), ref, boundBy, entry, capabilityClass, members, caller,
                    experienceClassification);
        }
        return fallbackPath(version, label, facet.code(), ref, boundBy, entry, capabilityClass, members, live, caller);
    }

    private Decision capabilityPath(KnowledgeVersion version, String label, String facet, String ref, String boundBy,
                                    AspectAuthorityMap.AspectAuthority entry, String capabilityClass,
                                    List<String> members, CallerIdentity caller,
                                    com.isc.edrak.common.Classification experienceClassification) {
        if (capabilityClass == null || members.isEmpty()) {
            return Decision.refuse("No capability is bound to "
                    + (capabilityClass == null ? "a class for the " + facet + " aspect" : "the class " + capabilityClass)
                    + "; the " + facet + " aspect is decided by " + fallbackWords(entry.fallbackFunction())
                    + ", a person.");
        }
        var agentId = caller.agentId();
        if (agentId == null || roles.assignedClassOf(agentId).orElse(null) != AgentClass.CAPABILITY_AGENT) {
            return Decision.refuse("Only an agent EdrakQi has registered as a CAPABILITY_AGENT decides an aspect; "
                    + agentId + " is not one.");
        }
        var capability = capabilities.findByRegistryId(agentId).orElse(null);
        if (capability == null) {
            return Decision.refuse(agentId + " is not a registered capability.");
        }
        var bound = bindings().confirmedClassOf(agentId).orElse(null);
        if (bound == null) {
            return Decision.refuse(agentId + " has no confirmed capability class: a declared class is evidence, "
                    + "not authority, until a person confirms the binding.");
        }
        if (!bound.equalsIgnoreCase(capabilityClass)) {
            return Decision.refuse(agentId + " speaks for " + bound + "; the " + facet + " aspect belongs to "
                    + capabilityClass + ".");
        }
        if (caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return Decision.refuse("An agent credential carrying " + CallerIdentity.SCOPE_VALIDATE
                    + " violates NO_AGENT_CREDENTIAL_WITH_VALIDATE_SCOPE; refused.");
        }
        if (!caller.hasScope(CallerIdentity.SCOPE_CONFIRM_ASPECT)) {
            return Decision.refuse("Deciding an aspect needs the " + CallerIdentity.SCOPE_CONFIRM_ASPECT
                    + " scope, which this credential does not carry.");
        }
        if (!capability.getClassification().isAtLeastAsSensitiveAs(version.getClassification())) {
            return Decision.refuse(label + " is classified above " + agentId + "'s ceiling ("
                    + capability.getClassification().name() + ").");
        }
        // ADR-068 §3.1: the experience's classification must be within the ceiling too, not only the evidence's.
        if (!capability.getClassification().isAtLeastAsSensitiveAs(experienceClassification)) {
            return Decision.refuse(ref + " is classified above " + agentId + "'s ceiling ("
                    + capability.getClassification().name() + ").");
        }
        // ADR-068 §3.1, ADR-004: the proposer and the confirmer are always two identities.
        var proposer = version.getCreatedBy();
        if (proposer != null && (proposer.equals(caller.subject()) || proposer.equals(agentId)
                || proposer.equals(capability.getRegistryId()))) {
            return Decision.refuse(label + " was proposed by " + agentId + "; a capability never confirms or "
                    + "refuses what it proposed itself.");
        }
        var function = blankToNull(capability.getOwnerFunction()) == null ? caller.function()
                : capability.getOwnerFunction();
        return new Decision(new AspectGrant(version.getId(), caller.subject(), facet, ref, boundBy,
                AspectGrant.PATH_CAPABILITY, capabilityClass, agentId, agentId, function, entry.mapRef()), null);
    }

    private Decision fallbackPath(KnowledgeVersion version, String label, String facet, String ref, String boundBy,
                                  AspectAuthorityMap.AspectAuthority entry, String capabilityClass,
                                  List<String> members, List<ExperienceVersion> live, CallerIdentity caller) {
        if (caller.actorType() != ActorType.HUMAN) {
            return Decision.refuse("The fallback authority for an aspect is a person's.");
        }
        if (!members.isEmpty()) {
            return Decision.refuse("The " + facet + " aspect is decided by the capability bound to "
                    + capabilityClass + " (" + String.join(", ", members) + "); the fallback function does not "
                    + "act while one is bound.");
        }
        if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return Decision.refuse("Deciding an aspect as its fallback authority needs the "
                    + CallerIdentity.SCOPE_VALIDATE + " scope.");
        }
        var fallback = blankToNull(entry.fallbackFunction());
        if (fallback == null) {
            return Decision.refuse("The confirmed authority map names no fallback function for the " + facet
                    + " aspect.");
        }
        if (AspectAuthorityMap.AspectAuthority.AREA.equalsIgnoreCase(fallback)) {
            // The experience's area, and the evidence's own domains: the area's function may not confirm, as an
            // aspect, knowledge in a domain it could not confirm through the ordinary door.
            var domains = new ArrayList<String>(domainsOf(live));
            if (version.getDomainCodes() != null) {
                version.getDomainCodes().stream().filter(d -> !domains.contains(d)).forEach(domains::add);
            }
            if (!authority.canValidate(caller, domains)) {
                return Decision.refuse("The " + facet + " aspect is decided by whoever holds confirmation authority "
                        + "over the experience's area " + domains + "; " + caller.function() + " does not.");
            }
        } else if (!fallback.equalsIgnoreCase(caller.function())) {
            return Decision.refuse("The " + facet + " aspect is decided by " + fallback.toUpperCase(Locale.ROOT)
                    + "; " + caller.function() + " is not that function.");
        }
        return new Decision(new AspectGrant(version.getId(), caller.subject(), facet, ref, boundBy,
                AspectGrant.PATH_FALLBACK, capabilityClass, null, caller.subject(), caller.function(),
                entry.mapRef()), null);
    }

    /**
     * Every PROPOSED version among {@code proposed} that is filed against one mapped facet of an experience, and who
     * owes the decision. Computed on read; empty while the switch is off or in dry run (C-15).
     */
    @Transactional(readOnly = true)
    public List<Awaiting> awaiting(Collection<KnowledgeVersion> proposed) {
        if (!properties.on() || properties.dryRun() || proposed.isEmpty()) {
            return List.of();
        }
        var map = map();
        if (map.entries().isEmpty()) {
            return List.of();
        }
        // Which experiences cite which knowledge, once for the whole board.
        var citedBy = new HashMap<String, Set<String>>();
        jdbc.query("SELECT DISTINCT e.public_id, r.ref FROM experience_version v JOIN experience e ON e.id = v.experience_id "
                        + "CROSS JOIN LATERAL unnest(v.knowledge_refs) AS r(ref) WHERE v.state IN ('CONFIRMED','PROPOSED')",
                rs -> {
                    citedBy.computeIfAbsent(rs.getString("ref"), k -> new LinkedHashSet<>()).add(rs.getString("public_id"));
                });
        var membersByClass = new HashMap<String, List<String>>();
        var out = new ArrayList<Awaiting>();
        for (var v : proposed) {
            if (v.getState() != LifecycleState.PROPOSED) {
                continue;
            }
            var tags = facetTagsOf(v);
            if (tags.size() != 1 || !constitutionalTagsOf(v).isEmpty()) {
                continue;
            }
            var code = tags.iterator().next();
            var facet = ExperienceFacets.byCode(code);
            if (facet == null || (facet.structural() && !CAPABILITIES_FACET.equals(code))) {
                continue;
            }
            var entry = map.forFacet(code).orElse(null);
            if (entry == null) {
                continue;
            }
            var refs = new LinkedHashSet<String>();
            concepts(v).stream().filter(c -> c.startsWith(ExperienceFacets.EXPERIENCE_TAG_PREFIX))
                    .map(c -> c.substring(ExperienceFacets.EXPERIENCE_TAG_PREFIX.length())).forEach(refs::add);
            refs.addAll(citedBy.getOrDefault(v.getEntry().getPublicId(), Set.of()));
            if (refs.isEmpty()) {
                continue;
            }
            var capabilityClass = blankToNull(entry.capabilityClass());
            var members = capabilityClass == null ? List.<String>of()
                    : membersByClass.computeIfAbsent(capabilityClass, c -> bindings().confirmedMembersOf(c));
            String owedBy;
            List<String> owners;
            if (!members.isEmpty()) {
                owedBy = "the capability class " + capabilityClass + " (" + String.join(", ", members) + ")";
                owners = List.of("CAPABILITY:" + capabilityClass);
            } else {
                owedBy = fallbackWords(entry.fallbackFunction());
                var fallback = blankToNull(entry.fallbackFunction());
                owners = fallback == null || AspectAuthorityMap.AspectAuthority.AREA.equalsIgnoreCase(fallback)
                        ? List.of() : List.of(fallback.toUpperCase(Locale.ROOT));
            }
            out.add(new Awaiting(v.getEntry().getPublicId(), v.getVersion(), v.getTitle(), code, List.copyOf(refs),
                    capabilityClass, entry.fallbackFunction(), owedBy, owners, v.getDomainCodes(), v.getCreatedAt()));
        }
        out.sort(Comparator.comparing(Awaiting::since));
        return out;
    }

    /**
     * Confirming a version supersedes the entry's confirmed version and overtakes its older drafts
     * ({@code KnowledgeLifecycleService}). An aspect authority decides one facet, so it may retire only versions filed
     * against exactly that facet: never a confirmed version filed against another facet or none, and never another
     * facet's draft.
     */
    private Decision retiresOnlyItsOwnFacet(KnowledgeVersion version, Decision decision) {
        var facet = decision.grant().facet();
        var foreign = new ArrayList<String>();
        jdbc.query("SELECT version, state, concept_codes FROM knowledge_version WHERE knowledge_id = ? AND id <> ? "
                        + "AND (state = 'CONFIRMED' OR (state = 'PROPOSED' AND version < ?)) ORDER BY version",
                rs -> {
                    var array = rs.getArray("concept_codes");
                    var codes = array == null ? new String[0] : (String[]) array.getArray();
                    var tags = new LinkedHashSet<String>();
                    for (var c : codes) {
                        if (c != null && c.startsWith(ExperienceFacets.TAG_PREFIX)) {
                            tags.add(c.substring(ExperienceFacets.TAG_PREFIX.length()));
                        }
                    }
                    if (!tags.equals(Set.of(facet))) {
                        foreign.add("v" + rs.getLong("version") + " (" + rs.getString("state") + ", "
                                + (tags.isEmpty() ? "no facet" : String.join(", ", tags)) + ")");
                    }
                }, version.getEntry().getId(), version.getId(), version.getVersion());
        if (foreign.isEmpty()) {
            return decision;
        }
        return Decision.refuse("Confirming " + version.getEntry().getPublicId() + " v" + version.getVersion()
                + " would retire " + String.join(", ", foreign) + ", which is not the " + facet
                + " aspect; it is decided through the ordinary confirmation.");
    }

    /** The most sensitive classification among the experience's live versions, else among all of them. */
    private com.isc.edrak.common.Classification classificationOf(java.util.UUID experienceId,
                                                                 List<ExperienceVersion> live) {
        var pool = live.isEmpty() ? experienceVersions.findByExperienceIdOrderByVersionAsc(experienceId) : live;
        var out = com.isc.edrak.common.Classification.PUBLIC;
        for (var v : pool) {
            if (v.getClassification() != null && v.getClassification().isAtLeastAsSensitiveAs(out)) {
                out = v.getClassification();
            }
        }
        return out;
    }

    private AspectAuthorityMap map() {
        var map = maps.getIfAvailable();
        return map == null ? EMPTY_MAP : map;
    }

    private CapabilityClassBindings bindings() {
        var b = bindings.getIfAvailable();
        return b == null ? NO_BINDINGS : b;
    }

    private static final AspectAuthorityMap EMPTY_MAP = new AspectAuthorityMap() {
        @Override
        public Optional<AspectAuthority> forFacet(String facetCode) {
            return Optional.empty();
        }

        @Override
        public List<AspectAuthority> entries() {
            return List.of();
        }
    };

    private static final CapabilityClassBindings NO_BINDINGS = new CapabilityClassBindings() {
        @Override
        public Optional<String> confirmedClassOf(String registryId) {
            return Optional.empty();
        }

        @Override
        public List<String> confirmedMembersOf(String capabilityClass) {
            return List.of();
        }
    };

    private List<ExperienceVersion> liveVersions(java.util.UUID experienceId) {
        return experienceVersions.findByExperienceIdOrderByVersionAsc(experienceId).stream()
                .filter(v -> v.getState() == LifecycleState.CONFIRMED || v.getState() == LifecycleState.PROPOSED)
                .toList();
    }

    /** The confirmed version's domains, else the latest live one's. */
    private static List<String> domainsOf(List<ExperienceVersion> live) {
        return live.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                .or(() -> live.isEmpty() ? Optional.empty() : Optional.of(live.get(live.size() - 1)))
                .map(ExperienceVersion::getDomainCodes).orElse(List.of());
    }

    private static List<String> concepts(KnowledgeVersion v) {
        return v.getConceptCodes() == null ? List.of() : v.getConceptCodes();
    }

    private static Set<String> facetTagsOf(KnowledgeVersion v) {
        var out = new LinkedHashSet<String>();
        concepts(v).stream().filter(c -> c != null && c.startsWith(ExperienceFacets.TAG_PREFIX))
                .map(c -> c.substring(ExperienceFacets.TAG_PREFIX.length())).forEach(out::add);
        return out;
    }

    /** Concept codes that make a version evidence for the constitutional gate: {@code principle:} and {@code vision:}. */
    public static final List<String> CONSTITUTIONAL_PREFIXES = List.of("principle:", "vision:");

    /**
     * The concept codes among these that make a version the constitutional gate's evidence. Such evidence is only a
     * person's to confirm, on the ordinary path: never on the aspect path, never under a standing rule (ADR-068 §3.1,
     * vision statements §6).
     */
    public static List<String> constitutionalTags(java.util.Collection<String> concepts) {
        return concepts == null ? List.of() : concepts.stream().filter(c -> c != null && CONSTITUTIONAL_PREFIXES
                .stream().anyMatch(p -> c.toLowerCase(Locale.ROOT).startsWith(p))).toList();
    }

    private static List<String> constitutionalTagsOf(KnowledgeVersion v) {
        return constitutionalTags(concepts(v));
    }

    private static String fallbackWords(String fallback) {
        var f = blankToNull(fallback);
        if (f == null) {
            return "nobody the map names";
        }
        return AspectAuthorityMap.AspectAuthority.AREA.equalsIgnoreCase(f)
                ? "whoever holds confirmation authority over the experience's area"
                : f.toUpperCase(Locale.ROOT);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
