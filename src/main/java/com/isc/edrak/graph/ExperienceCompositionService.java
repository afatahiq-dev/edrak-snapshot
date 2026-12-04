package com.isc.edrak.graph;

import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.pattern.ExperiencePatternRepository;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The composition between experiences: carrying it onto the record, and
 * reading it back.
 *
 * <p>ISC manufactures experiences, and some are ingredients of others. Every
 * reveal the console's conversation makes already says so — it carries a
 * {@code kind} (NEW, REMEDY, EXTENSION, MERGE) and a {@code relatesTo}, and
 * the agent's instruction (rule 5) <em>requires</em> the model to say how the
 * experience it sees connects to one ISC already holds. Until this class, that
 * sentence was shown to the person and then dropped: the recorded experience
 * knew nothing of the experience it remedies, and the portfolio was a list of
 * orphans.
 *
 * <p>Two rules shape what follows.
 *
 * <p><strong>Every relation is a proposal.</strong> A relation between two
 * experiences is a claim about the enterprise, exactly like the knowledge that
 * states it, and it is governed the same way (ADR-004, ADR-009): the model
 * proposes, a person with authority over the area confirms, and only a
 * confirmed edge is drawn in the graph. Nothing here confirms anything.
 *
 * <p><strong>A relation nobody can resolve is not recorded.</strong> A
 * {@code relatesTo} that names something not on the record, or names a word
 * that is both an experience and a pattern, produces no edge and a sentence
 * saying why. Guessing would write a claim nobody made against an object
 * nobody named, and an unfounded edge is worse than a lost hint: the hint is
 * still in the conversation, and the conversation keeps the latest reveal
 * that carried it.
 */
@Service
public class ExperienceCompositionService {

    private static final Logger log = LoggerFactory.getLogger(ExperienceCompositionService.class);

    /** As much of a reveal's own words as belongs on an edge as its reason. */
    private static final int RATIONALE_LIMIT = 1_000;

    private final RelationshipService relationships;
    private final ExperienceRepository experiences;
    private final ExperienceVersionRepository experienceVersions;
    private final ExperiencePatternRepository patterns;

    public ExperienceCompositionService(RelationshipService relationships,
                                        ExperienceRepository experiences,
                                        ExperienceVersionRepository experienceVersions,
                                        ExperiencePatternRepository patterns) {
        this.relationships = relationships;
        this.experiences = experiences;
        this.experienceVersions = experienceVersions;
        this.patterns = patterns;
    }

    /**
     * The relation word for a reveal's kind, when the thing it names is
     * another experience.
     *
     * <p>Three of the four kinds name an experience and each names a
     * different claim, so each gets its own word. NEW names none — and when a
     * reveal marked NEW names one anyway, the conversation has said these two
     * belong together without saying how, which is what {@code RELATES_TO}
     * means and all that may honestly be recorded.
     */
    public static RelationshipType relationFor(String revealKind) {
        var kind = revealKind == null ? "" : revealKind.strip().toUpperCase();
        return switch (kind) {
            case "REMEDY" -> RelationshipType.REMEDIES;
            case "EXTENSION" -> RelationshipType.EXTENDS;
            case "MERGE" -> RelationshipType.COMPOSED_OF;
            default -> RelationshipType.RELATES_TO;
        };
    }

    /**
     * What became of one name in a reveal's {@code relatesTo}.
     *
     * @param named    the identifier the reveal gave, as it gave it
     * @param relation the relation proposed, or null when none was
     * @param note     why nothing was proposed, or null when one was
     */
    public record Carried(String named, String relation, String relationshipPublicId,
                          String target, String note) {

        public boolean isProposed() {
            return relation != null;
        }
    }

    /**
     * Carries a reveal's relation onto the record, as proposals.
     *
     * <p>Called when an experience has just been recorded from a reveal that
     * named another experience. Each name is resolved on its own and each
     * proposal is its own transaction: one relation that cannot be resolved
     * must not cost the others, and none of them may cost the experience that
     * has already been written.
     *
     * @param experiencePublicId the experience just recorded — the source of every edge
     * @param revealKind         the reveal's kind: NEW, REMEDY, EXTENSION or MERGE
     * @param relatesTo          the reveal's {@code relatesTo}, as the model wrote it
     * @param rationale          why the relation holds, in the reveal's own words
     * @param domainCodes        the areas the edge is filed under — they decide who confirms;
     *                           the experience's own areas when none is given
     */
    public List<Carried> carry(String experiencePublicId, String revealKind, List<String> relatesTo,
                               String rationale, List<String> domainCodes, CallerIdentity caller) {
        if (relatesTo == null || relatesTo.isEmpty()) {
            return List.of();
        }
        var source = experiences.findByPublicId(experiencePublicId)
                .or(() -> experiences.findByCode(experiencePublicId))
                .orElse(null);
        if (source == null) {
            return List.of(new Carried(experiencePublicId, null, null, null,
                    "No experience is named " + experiencePublicId + ", so nothing could be related to it."));
        }
        var areas = domainCodes == null || domainCodes.isEmpty()
                ? nameableVersion(source.getId()).map(ExperienceVersion::getDomainCodes).orElse(List.of())
                : domainCodes;
        var reason = shorten(rationale);

        var out = new ArrayList<Carried>();
        // The same name twice is the same claim; the store would answer with
        // the same edge, but saying it once keeps the sentence honest.
        for (var named : new LinkedHashSet<>(relatesTo.stream()
                .filter(java.util.Objects::nonNull).map(String::strip).filter(s -> !s.isEmpty()).toList())) {
            out.add(carryOne(source.getId(), experiencePublicId, named, revealKind, reason, areas, caller));
        }
        return out;
    }

    private Carried carryOne(UUID sourceId, String sourcePublicId, String named, String revealKind,
                             String reason, List<String> areas, CallerIdentity caller) {
        var experience = experiences.findByPublicId(named).or(() -> experiences.findByCode(named));
        var pattern = patterns.findByPublicId(named).or(() -> patterns.findByCode(named));

        if (experience.isPresent() && pattern.isPresent()) {
            // One word, two objects. Which one the conversation meant is a
            // question for the person, not a coin toss: an edge to the wrong
            // one is indistinguishable, once recorded, from an edge someone meant.
            return new Carried(named, null, null, null, "\"" + named + "\" is both an experience ("
                    + experience.get().getPublicId() + ") and a pattern (" + pattern.get().getPublicId()
                    + "), so nothing was related: say which one you mean.");
        }
        if (experience.isEmpty() && pattern.isEmpty()) {
            return new Carried(named, null, null, null, "Nothing on ISC's record is named \"" + named
                    + "\", so no relation was recorded. Name the experience by its identifier, or record it first.");
        }
        if (experience.isPresent() && experience.get().getId().equals(sourceId)) {
            return new Carried(named, null, null, null,
                    "An experience relates to itself by being itself; no relation was recorded.");
        }

        // A pattern target is INSTANTIATES whatever the reveal's kind said:
        // the kind describes how this experience stands to another
        // experience, and a pattern is not one. The kind's own word would be
        // a relation the vocabulary does not hold between these two objects.
        var type = pattern.isPresent() ? RelationshipType.INSTANTIATES : relationFor(revealKind);
        var target = pattern.isPresent() ? pattern.get().getPublicId() : experience.get().getPublicId();
        try {
            var proposed = relationships.propose(type, sourcePublicId, target, areas,
                    // Nothing measured how likely this relation is. A number
                    // invented here would be read as a measurement.
                    null, reason, List.of(), List.of(), caller);
            return new Carried(named, type.name(), proposed.getPublicId(), target, null);
        } catch (RuntimeException refused) {
            // The experience is already on the record. A relation that cannot
            // be proposed is reported, never raised: it must not undo a
            // recording the person asked for.
            log.warn("Composition: {} {} {} was not proposed: {}", sourcePublicId, type, target,
                    refused.getMessage());
            return new Carried(named, null, null, target,
                    "The relation to " + target + " could not be proposed: " + refused.getMessage());
        }
    }

    /** One sentence a person can read, for what a carry did. */
    public static String sentence(List<Carried> carried) {
        if (carried == null || carried.isEmpty()) {
            return "";
        }
        var said = new ArrayList<String>();
        for (var c : carried) {
            said.add(c.isProposed()
                    ? "Proposed as a relation, for a person to confirm: this experience "
                            + phrase(RelationshipType.valueOf(c.relation()), true) + " " + c.target()
                            + " (" + c.relationshipPublicId() + ", PROPOSED)."
                    : c.note());
        }
        return String.join(" ", said);
    }

    // ── the read: the portfolio as a graph ──────────────────────────────────

    /**
     * One relation an experience stands in, from that experience's side.
     *
     * @param direction OUT when this experience is the source of the edge, IN when it is the target
     * @param sentence  the relation as a person reads it, from this experience's side
     */
    public record Related(String relationshipPublicId, String relation, String direction,
                          String sentence, String objectType, String publicId, String name,
                          String state, String rationale) {
    }

    /**
     * What an experience relates to and how — both the relations it asserts
     * and the ones asserted about it.
     *
     * <p>Proposals are included, marked as proposals, for the caller entitled
     * to see them: the whole point of carrying a reveal's relation onto the
     * record is that somebody can look at it and confirm it, and a read that
     * showed only confirmed edges would hide everything that needs a person.
     *
     * <p>Only experiences and patterns are returned. The other ends an
     * experience has — its capabilities, personas, principles, decisions and
     * episodes — are the {@code connected} read's business; this one answers
     * the question the portfolio asks, which is how ISC's experiences stand to
     * each other.
     */
    @Transactional(readOnly = true)
    public List<Related> relationsOf(String experienceRef, CallerIdentity caller) {
        var experience = experiences.findByPublicId(experienceRef)
                .or(() -> experiences.findByCode(experienceRef))
                .orElseThrow(() -> new com.isc.edrak.experience.ExperienceNotFoundException(experienceRef));
        var states = caller.mayReadProposals()
                ? List.of(RelationshipState.CONFIRMED, RelationshipState.PROPOSED)
                : List.of(RelationshipState.CONFIRMED);

        var out = new ArrayList<Related>();
        // Each edge only when the caller may read both of its ends, this
        // experience included: the rationale on an edge speaks for both.
        for (var state : states) {
            for (var edge : relationships.visibleTo(relationships.sourcedAt(experience.getId(), state), caller)) {
                describe(edge, edge.getTargetObjectType(), edge.getTargetObjectId(), true, caller)
                        .ifPresent(out::add);
            }
            for (var edge : relationships.visibleTo(relationships.targetedAt(experience.getId(), state), caller)) {
                describe(edge, edge.getSourceObjectType(), edge.getSourceObjectId(), false, caller)
                        .ifPresent(out::add);
            }
        }
        out.addAll(patternsOnTheRecord(experience, out));
        return List.copyOf(out);
    }

    /**
     * The patterns the experience's own confirmed version names.
     *
     * <p>A pattern link can be written in two places — {@code patternCodes} on
     * the version, which is confirmed with the version and emits no edge, and
     * an {@code INSTANTIATES} proposal carried from a reveal. Two records of
     * one fact drift, and the drift is invisible if each read shows only its
     * own half. So both appear here, each saying where it comes from: the
     * version's own patterns are RECORDED, a carried one is PROPOSED until
     * somebody confirms it, and a pattern that appears only as a proposal is
     * visibly not yet part of what the experience says about itself.
     */
    private List<Related> patternsOnTheRecord(com.isc.edrak.experience.Experience experience, List<Related> already) {
        var confirmed = experienceVersions.findByExperienceIdAndState(experience.getId(), LifecycleState.CONFIRMED)
                .stream().reduce((first, second) -> second).orElse(null);
        if (confirmed == null || confirmed.getPatternCodes() == null) {
            return List.of();
        }
        var namedAlready = already.stream().map(Related::publicId).collect(java.util.stream.Collectors.toSet());
        var out = new ArrayList<Related>();
        for (var code : confirmed.getPatternCodes()) {
            if (code == null || code.isBlank() || namedAlready.contains(code)) {
                continue;
            }
            out.add(new Related(null, RelationshipType.INSTANTIATES.name(), "OUT",
                    "This experience instantiates " + code + " (on its own record)",
                    CanonicalObjectType.EXPERIENCE_PATTERN.name(), code, code, "RECORDED",
                    "named by the experience's confirmed version"));
        }
        return out;
    }

    private Optional<Related> describe(KnowledgeRelationship edge, CanonicalObjectType otherType,
                                       UUID otherId, boolean outward, CallerIdentity caller) {
        if (otherType != CanonicalObjectType.EXPERIENCE
                && otherType != CanonicalObjectType.EXPERIENCE_PATTERN) {
            return Optional.empty();
        }
        String publicId;
        String name;
        if (otherType == CanonicalObjectType.EXPERIENCE) {
            var other = experiences.findById(otherId).orElse(null);
            var version = nameableVersion(otherId).orElse(null);
            // A neighbour the caller may not read is not named. The relation
            // is real, but naming it would say through the graph what the
            // classification says may not be said.
            if (other == null || version == null || !caller.mayRead(version.getClassification())) {
                return Optional.empty();
            }
            publicId = other.getPublicId();
            name = version.getName();
        } else {
            var other = patterns.findById(otherId).orElse(null);
            if (other == null) {
                return Optional.empty();
            }
            publicId = other.getPublicId();
            name = other.getCode();
        }
        var phrase = phrase(edge.getRelationshipType(), outward);
        return Optional.of(new Related(edge.getPublicId(), edge.getRelationshipType().name(),
                outward ? "OUT" : "IN", "This experience " + phrase + " " + (name == null ? publicId : name)
                + (edge.getState() == RelationshipState.PROPOSED ? " (proposed, awaiting a person)" : ""),
                otherType.name(), publicId, name, edge.getState().name(), edge.getRationale()));
    }

    /** The relation as a person says it, from the side being read. */
    private static String phrase(RelationshipType type, boolean outward) {
        return switch (type) {
            case REMEDIES -> outward ? "remedies" : "is remedied by";
            case EXTENDS -> outward ? "extends" : "is extended by";
            case COMPOSED_OF -> outward ? "is composed of" : "is an ingredient of";
            case INSTANTIATES -> outward ? "instantiates the pattern" : "is instantiated by";
            case RELATES_TO -> "relates to";
            default -> type.name().toLowerCase().replace('_', ' ');
        };
    }

    /**
     * The version an experience is named by: the confirmed one, else the
     * latest — an experience proposed an hour ago has no confirmed version
     * and is still the thing the relation points at.
     */
    private Optional<ExperienceVersion> nameableVersion(UUID experienceId) {
        return experienceVersions.findByExperienceIdAndState(experienceId, LifecycleState.CONFIRMED)
                .or(() -> experienceVersions.findByExperienceIdOrderByVersionAsc(experienceId).stream()
                        .reduce((first, second) -> second));
    }

    private static String shorten(String rationale) {
        if (rationale == null || rationale.isBlank()) {
            return null;
        }
        var text = rationale.strip();
        return text.length() <= RATIONALE_LIMIT ? text : text.substring(0, RATIONALE_LIMIT).stripTrailing() + "…";
    }
}
