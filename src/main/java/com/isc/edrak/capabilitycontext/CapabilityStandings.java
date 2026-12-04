package com.isc.edrak.capabilitycontext;

import com.isc.edrak.governance.RefusedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * How a capability reference stands in ISC's register (ADR-086), read the same
 * way wherever a reference is named: an experience's or a service's
 * {@code capabilityRefs}, a journey step, the readiness review.
 *
 * <p>A reference is an ISC capability (confirmed, or still proposed), a builder
 * block (confirmed by a person, or only announced), retired, a declared gap
 * ({@code gap.<id>}), or unknown.
 */
@Component
public class CapabilityStandings {

    /** The refusal when an experience or service is confirmed naming a capability the register does not hold. */
    public static final String REFUSAL_UNRESOLVED = "CAPABILITY_REF_UNRESOLVED";

    private static final Pattern GAP = Pattern.compile("^gap\\.[A-Za-z0-9_.\\-]+$");

    public enum Status {
        ISC_CONFIRMED, ISC_PROPOSED, BUILDER_CONFIRMED, BUILDER_ANNOUNCED, RETIRED, GAP, UNKNOWN;

        /** A person stands behind it: an ISC capability ISC provides, or a builder block a person confirmed. */
        public boolean guaranteed() {
            return this == ISC_CONFIRMED || this == BUILDER_CONFIRMED;
        }

        /** It names something the register holds and has not retired. */
        public boolean held() {
            return this == ISC_CONFIRMED || this == ISC_PROPOSED || this == BUILDER_CONFIRMED
                    || this == BUILDER_ANNOUNCED;
        }
    }

    /** @param capability the register row, when the reference names one */
    public record Standing(String ref, Status status, CapabilityReference capability) {

        /** What a person reads about it, one clause. */
        public String words() {
            return switch (status) {
                case ISC_CONFIRMED -> "an ISC capability, confirmed by " + capability.getConfirmedBy();
                case ISC_PROPOSED -> "an ISC capability still proposed: a person of "
                        + capability.getOwnerFunction() + " (or the Knowledge Office) has not confirmed it";
                case BUILDER_CONFIRMED -> "a builder block, confirmed by " + capability.getConfirmedBy();
                case BUILDER_ANNOUNCED -> "a builder block " + announcer(capability)
                        + " announced, which no person of ISC has confirmed";
                case RETIRED -> "retired by " + capability.getRetiredBy() + "; nothing may rest on it";
                case GAP -> "a declared gap";
                case UNKNOWN -> "not in ISC's register";
            };
        }
    }

    private final CapabilityReferenceRepository capabilities;
    private final CapabilityAliasRepository aliases;

    public CapabilityStandings(CapabilityReferenceRepository capabilities, CapabilityAliasRepository aliases) {
        this.capabilities = capabilities;
        this.aliases = aliases;
    }

    /** {@code gap.<id>}: what a journey writes for a step no capability serves. */
    public static boolean isGapRef(String ref) {
        return ref != null && GAP.matcher(ref.strip()).matches();
    }

    /** The register row a reference names: its registry id, its {@code CAP-} id, or any alias it was announced under. */
    @Transactional(readOnly = true)
    public Optional<CapabilityReference> find(String ref) {
        if (ref == null || ref.isBlank()) {
            return Optional.empty();
        }
        var r = ref.strip();
        return capabilities.findByRegistryId(r)
                .or(() -> capabilities.findByPublicId(r))
                .or(() -> aliases.findByAlias(r).flatMap(a -> capabilities.findById(a.getCapabilityId())));
    }

    @Transactional(readOnly = true)
    public Standing of(String ref) {
        var found = find(ref);
        if (found.isEmpty()) {
            return new Standing(ref, isGapRef(ref) ? Status.GAP : Status.UNKNOWN, null);
        }
        return new Standing(ref, statusOf(found.get()), found.get());
    }

    public static Status statusOf(CapabilityReference c) {
        if (c.getState() == CapabilityState.RETIRED) {
            return Status.RETIRED;
        }
        if (c.getKind() == CapabilityKind.ISC) {
            return c.getState() == CapabilityState.CONFIRMED ? Status.ISC_CONFIRMED : Status.ISC_PROPOSED;
        }
        return c.getState() == CapabilityState.CONFIRMED ? Status.BUILDER_CONFIRMED : Status.BUILDER_ANNOUNCED;
    }

    /** Where an agent finds the ids the register holds: the MCP tool, and the REST list a person reads. */
    public static final String WHERE_TO_LOOK = "edrak.get_definitions with kind CAPABILITY (GET /api/v1/isc-capabilities)";

    /**
     * The declared gap a free-text capability is written as: {@code gap.<slug>}, the slug the text's own words in
     * lower-case ASCII, joined by hyphens, at most 48 characters. Stable (the same words give the same gap) and always
     * a valid gap reference: words with no ASCII letter or digit (Arabic, say) take {@code cap-} and the first eight
     * hex digits of their SHA-256. A reference that already is a declared gap is returned as it is.
     */
    public static String gapRefFor(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        var stripped = text.strip();
        if (isGapRef(stripped)) {
            return stripped;
        }
        var ascii = java.text.Normalizer.normalize(stripped, java.text.Normalizer.Form.NFKD)
                .replaceAll("\\p{M}+", "").toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (ascii.length() > 48) {
            ascii = ascii.substring(0, 48).replaceAll("-+$", "");
        }
        if (ascii.isEmpty()) {
            try {
                var digest = java.security.MessageDigest.getInstance("SHA-256")
                        .digest(stripped.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                ascii = "cap-" + java.util.HexFormat.of().formatHex(digest).substring(0, 8);
            } catch (java.security.NoSuchAlgorithmException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
        return "gap." + ascii;
    }

    /**
     * References as a confirmation can take them: each one the register holds (not retired) or a declared gap kept;
     * each other one written as its declared gap ({@link #gapRefFor}), with the original wording kept beside it.
     *
     * @param refs      what can be confirmed, in order, without duplicates
     * @param rewritten each original wording that was rewritten, and the gap it became
     */
    public record Resolvable(List<String> refs, java.util.Map<String, String> rewritten) {
    }

    @Transactional(readOnly = true)
    public Resolvable resolvable(java.util.Collection<String> refs) {
        var out = new java.util.LinkedHashSet<String>();
        var rewritten = new java.util.LinkedHashMap<String, String>();
        for (var ref : refs == null ? List.<String>of() : refs) {
            if (ref == null || ref.isBlank()) {
                continue;
            }
            var s = of(ref.strip());
            if (s.status() == Status.UNKNOWN || s.status() == Status.RETIRED) {
                var gap = gapRefFor(ref);
                rewritten.put(ref.strip(), gap);
                out.add(gap);
            } else {
                out.add(ref.strip());
            }
        }
        return new Resolvable(List.copyOf(out), java.util.Collections.unmodifiableMap(rewritten));
    }

    /**
     * What a proposer is told about the references they named: each one the register does not hold, or holds
     * without a person standing behind it, and how to fix it. Empty when every reference is guaranteed or a declared
     * gap.
     */
    @Transactional(readOnly = true)
    public List<String> warnings(List<String> refs) {
        var out = new ArrayList<String>();
        for (var ref : refs == null ? List.<String>of() : refs) {
            var s = of(ref);
            switch (s.status()) {
                case UNKNOWN, RETIRED -> out.add("capabilityRefs: '" + ref + "' is " + s.words() + ". Confirming is "
                        + "refused (" + REFUSAL_UNRESOLVED + ") until it is " + howToFix(ref) + ".");
                case ISC_PROPOSED, BUILDER_ANNOUNCED -> out.add("capabilityRefs: '" + ref + "' is " + s.words()
                        + ". The experience cannot be build-ready on it until a person confirms it.");
                default -> { }
            }
        }
        return List.copyOf(out);
    }

    /** How to fix one unresolved reference: name the register's id, or write it as its declared gap. */
    static String howToFix(String ref) {
        return "the id of a capability in ISC's register (look it up with " + WHERE_TO_LOOK + ") or, for what "
                + "ISC does not hold yet, the declared gap " + gapRefFor(ref);
    }

    /**
     * At confirmation, every reference resolves to a register row that is not retired, or is a declared gap.
     *
     * @param what the object being confirmed, in words, e.g. "EXP-00000012 v3"
     */
    @Transactional(readOnly = true)
    public void requireResolvable(List<String> refs, String what) {
        var bad = new ArrayList<String>();
        var fixes = new ArrayList<String>();
        for (var ref : refs == null ? List.<String>of() : refs) {
            var s = of(ref);
            if (s.status() == Status.UNKNOWN || s.status() == Status.RETIRED) {
                bad.add("'" + ref + "' (" + s.words() + ")");
                fixes.add("'" + ref + "' → a register id, or " + gapRefFor(ref));
            }
        }
        if (!bad.isEmpty()) {
            throw new RefusedException(REFUSAL_UNRESOLVED, 409, what + " names " + bad.size()
                    + " capability reference(s) ISC's register does not hold: " + String.join("; ", bad) + ".",
                    "Propose a new version with each of them replaced: " + String.join("; ", fixes) + ". The register's "
                            + "ids are listed by " + WHERE_TO_LOOK + "; a person proposes a missing ISC capability "
                            + "with POST /api/v1/isc-capabilities, and a declared gap is filed for ISC to own once the "
                            + "journey declares it. A person decides; nothing was confirmed.",
                    "capabilityRefs");
        }
    }

    private static String announcer(CapabilityReference c) {
        var source = c.getRegistrySource();
        if (source == null || source.isBlank()) {
            return "a builder";
        }
        var colon = source.indexOf(':');
        return colon > 0 ? source.substring(0, colon) : source;
    }
}
