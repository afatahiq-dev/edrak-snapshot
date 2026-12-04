package com.isc.edrak.aspectauthority.gate;

import com.isc.edrak.constitution.vision.VisionStatementReader.VisionStatement;
import com.isc.edrak.decision.DecisionRecordRepository;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.review.ExperienceFacets;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The one definition of "confirmed evidence bound to an experience that carries a constitutional tag"
 * ({@code vision:<code>}, {@code principle:<code>}), shared by the constitutional gate ({@link ConstitutionalRecord},
 * check C-3 and C-2) and by EdrakQi's ask for what a vision statement needs (vision statements §6), so that what
 * EdrakQi stops asking for is exactly what the gate counts as addressed.
 *
 * <p>Mirrors how a tagged facet is covered: CONFIRMED knowledge whose concept codes carry the tag and that is bound
 * to the experience (it carries {@code experience:<EXP>} or the experience version cites it), or a CONFIRMED
 * decision filed for the experience whose text carries the token as a whole word. Proposed evidence never counts.
 *
 * <p>To address a vision statement the evidence must also carry every facet the statement expects (V108; vision
 * statements §5, condition 3): {@code facet:<code>} among the knowledge's concept codes, or the same token in the
 * decision's text. Tagged evidence that lacks one does not address the statement; what the closest of it lacks is
 * kept, so the gate's reason and EdrakQi's ask both name the missing facets.
 *
 * <p>Ruling A5 (Architecture, 1 November 2026): evidence answers the version it was given for. It counts for version N
 * when it carries {@code experienceVersion:<EXP>@N}, when version N cites it, or when it carries {@code experience:<EXP>}
 * and was confirmed no earlier than version N was. Evidence for an earlier version does not silently satisfy a changed
 * experience: a person carries it forward by confirming it for N.
 */
@Component
public class ConstitutionalEvidence {

    /**
     * How far the confirmed evidence bound to an experience goes toward one vision statement.
     *
     * @param refs  the evidence that addresses it: tagged and carrying every expected facet
     * @param lacks when nothing addresses it but some evidence is tagged for it, the expected facets the closest of
     *              that evidence lacks; empty otherwise
     */
    public record Addressing(List<String> refs, List<String> lacks) {

        public Addressing {
            refs = refs == null ? List.of() : List.copyOf(refs);
            lacks = lacks == null ? List.of() : List.copyOf(lacks);
        }

        public boolean addressed() {
            return !refs.isEmpty();
        }

        static Addressing of(List<Tagged> tagged) {
            var refs = tagged.stream().filter(t -> t.lacks().isEmpty()).map(Tagged::ref).toList();
            return new Addressing(refs, !refs.isEmpty() ? List.of() : tagged.stream().map(Tagged::lacks)
                    .min(Comparator.comparingInt(List::size)).orElse(List.of()));
        }
    }

    /** Confirmed evidence bound to the experience that carries a tag, and the expected facets it lacks. */
    record Tagged(String ref, List<String> lacks) {
    }

    /** The concept code that binds evidence to one version of an experience (ruling A5). */
    public static final String VERSION_TAG_PREFIX = "experienceVersion:";

    public static String versionTag(String experienceRef, long version) {
        return VERSION_TAG_PREFIX + experienceRef + "@" + version;
    }

    private final ExperienceRepository experiences;
    private final ExperienceVersionRepository versions;
    private final DecisionRecordRepository decisions;
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactions;

    public ConstitutionalEvidence(ExperienceRepository experiences, ExperienceVersionRepository versions,
                                  DecisionRecordRepository decisions, JdbcTemplate jdbc,
                                  PlatformTransactionManager transactions) {
        this.experiences = experiences;
        this.versions = versions;
        this.decisions = decisions;
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    /**
     * How the confirmed evidence for one version of an experience addresses one vision statement, as check C-3
     * reads it. Nothing addresses it when the experience or the version is not on the record.
     *
     * @param version the version whose citations count, or null for the latest
     */
    public Addressing addressing(String experienceRef, Long version, VisionStatement statement) {
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        return read.execute(status -> {
            var e = experiences.findByPublicId(experienceRef).or(() -> experiences.findByCode(experienceRef))
                    .orElse(null);
            if (e == null) {
                return new Addressing(List.of(), List.of());
            }
            var v = version != null ? versions.findByExperienceIdAndVersion(e.getId(), version).orElse(null)
                    : versions.findByExperienceIdOrderByVersionAsc(e.getId()).stream().reduce((a, b) -> b).orElse(null);
            return v == null ? new Addressing(List.of(), List.of()) : addressing(e.getId(), e.getPublicId(), v, statement);
        });
    }

    /** The same, inside the caller's transaction, for an experience version already read. */
    Addressing addressing(UUID experienceId, String experienceRef, ExperienceVersion version,
                          VisionStatement statement) {
        return Addressing.of(tagged(experienceId, experienceRef, version, statement.tag(), statement.expectsFacets()));
    }

    /** The confirmed evidence bound to the experience version that carries {@code tag}, expecting no facet (C-2). */
    List<String> tagged(UUID experienceId, String experienceRef, ExperienceVersion version, String tag) {
        return tagged(experienceId, experienceRef, version, tag, List.of()).stream().map(Tagged::ref).toList();
    }

    /**
     * Whether the confirmed evidence of one version carrying {@code tag} answers it, with what the closest lacks: the
     * manufacturing engine's question, asked exactly as the gate asks it (ruling A5).
     */
    public Addressing answering(String experienceRef, long version, String tag, List<String> expects) {
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        return read.execute(status -> {
            var e = experiences.findByPublicId(experienceRef).orElse(null);
            var v = e == null ? null : versions.findByExperienceIdAndVersion(e.getId(), version).orElse(null);
            return v == null ? new Addressing(List.of(), List.of())
                    : Addressing.of(tagged(e.getId(), e.getPublicId(), v, tag, expects));
        });
    }

    /**
     * The confirmed evidence bound to the experience that carries {@code tag}: knowledge by concept code, decisions
     * filed for the experience by the token in their text; each with the facets of {@code expects} it does not carry.
     *
     * @param version the experience version judged: what it cites, its number and when it was confirmed
     */
    List<Tagged> tagged(UUID experienceId, String experienceRef, ExperienceVersion version, String tag,
                        List<String> expects) {
        var out = new ArrayList<Tagged>();
        var bound = ExperienceFacets.EXPERIENCE_TAG_PREFIX + experienceRef;
        var thisVersion = versionTag(experienceRef, version.getVersion());
        var since = sinceOf(version);
        var knowledgeRefs = version.getKnowledgeRefs();
        var cited = (knowledgeRefs == null ? List.<String>of() : knowledgeRefs).toArray(String[]::new);
        var expected = expects == null ? List.<String>of() : expects;
        jdbc.query("SELECT DISTINCT k.public_id, kv.concept_codes FROM knowledge_version kv "
                + "JOIN knowledge_entry k ON k.id = kv.knowledge_id WHERE kv.state = 'CONFIRMED' "
                + "AND kv.concept_codes @> ARRAY[?]::text[] AND (kv.concept_codes @> ARRAY[?]::text[] OR k.public_id = ANY(?) "
                + "OR (kv.concept_codes @> ARRAY[?]::text[] AND kv.validated_at >= ?)) "
                + "ORDER BY k.public_id", rs -> {
                    var codes = rs.getArray(2) == null ? new String[0] : (String[]) rs.getArray(2).getArray();
                    var carried = Arrays.asList(codes);
                    out.add(new Tagged(rs.getString(1), expected.stream()
                            .filter(f -> !carried.contains(ExperienceFacets.tag(f))).toList()));
                }, tag, thisVersion, cited, bound, java.sql.Timestamp.from(since));
        var token = wholeToken(tag);
        for (var d : decisions.findConfirmedForExperience(experienceId)) {
            // A decision answers the version it was confirmed for, or a later one only once confirmed again (A5).
            if (d.getValidatedAt() != null && d.getValidatedAt().isBefore(since)) {
                continue;
            }
            var text = String.join(" ", nz(d.getTitle()), nz(d.getContext()), nz(d.getDecision()), nz(d.getRationale()));
            if (token.matcher(text).find()) {
                out.add(new Tagged(d.getPublicId(), expected.stream()
                        .filter(f -> !wholeToken(ExperienceFacets.tag(f)).matcher(text).find()).toList()));
            }
        }
        return out;
    }

    /** When the version judged was confirmed (or proposed, if not yet confirmed): evidence older than that is for another. */
    private static java.time.Instant sinceOf(ExperienceVersion version) {
        return version.getValidatedAt() != null ? version.getValidatedAt() : version.getCreatedAt();
    }

    /** The token as a whole word: vision:mobile does not address vision:mobile-first. */
    private static Pattern wholeToken(String token) {
        return Pattern.compile("(?<![\\w:-])" + Pattern.quote(token) + "(?![\\w-])");
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
