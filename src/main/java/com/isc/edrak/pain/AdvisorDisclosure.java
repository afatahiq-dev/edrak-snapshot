package com.isc.edrak.pain;

import com.isc.edrak.constitution.ConstitutionInForce;
import com.isc.edrak.constitution.ConstitutionVersion;
import com.isc.edrak.provenance.CitationService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which pains may go to the external advisor (EOC-001 Article 11; ADR-090).
 *
 * <p>Article 11 as confirmed in production (PRN-00000031 v1) says: "Expert words never leave EdrakQi for an outside
 * agent." The owner's amendment of 27 October 2026 adds one exception: once a person at ISC confirms a pain, its
 * confirmed statement alone may go to the external advisor — never the expert's identity, the session or anything
 * else the expert said. Until a person confirms the amended version of the principle, nothing an expert said goes.
 *
 * <p><b>Expert-origin.</b> A pain is an expert's when any pain on its merge chain (itself, or a pain merged into it)
 * was heard from an expert: a {@code pain_observation} made in a BUSINESS_AGENT session (Nawaar's relationship over
 * MCP) or in a directed session (BAIP-001); a version proposed from such a session ({@code origin_ref}); or a version
 * whose words a seal bound to a fragment of such a session ({@code object_source_ref}). Deliberately wide: a pain a
 * customer brought and an expert also spoke to is held back too, until the amendment stands.
 *
 * <p><b>The amendment.</b> Detected on the record, not in configuration: the version of the principle
 * {@value #PRINCIPLE} in force ({@code ConstitutionInForce}: the CONFIRMED one once it has taken effect, the one it
 * superseded during an enactment's notice) carries the exception's sentence ({@value #EXCEPTION}), compared in the
 * citation matcher's normal form (case, whitespace, punctuation and diacritics folded). A rewording that drops the
 * sentence withdraws the exception; a PROPOSED version grants nothing, nor does a confirmed one still in its notice.
 * Read every time it is asked: the gate opens the day the amendment takes effect, and closes the day a version without
 * it does.
 *
 * <p><b>Weighing a proposed statement</b> (ADR-095 ruling 4, approved by the owner 2 November 2026; ADR-090 amendment
 * 1): "Helix may weigh an expert's proposed pain statement, with no identity, session or quote." It takes effect only
 * through Article 11's own text: when the version in force also carries {@value #PROPOSED_EXCEPTION}
 * ({@link #amendedForProposed()}), an expert's PROPOSED version may be weighed (PAIN_WEIGHT, {@link #mayBeWeighed}).
 * Nothing else changes: the ranking and the Helix feedback queue still send an expert's statement only once confirmed
 * ({@link #mayGoToAdvisor}, {@link #mayGo}, {@link #mayGoConfirmed}), and what leaves is the statement and the area.
 */
@Component
public class AdvisorDisclosure {

    /** The article the exception is part of. */
    public static final String PRINCIPLE = "eoc-11-bounded-disclosure";
    /** The exception's sentence, as the amendment words it (docs/constitution/amendments/2026-10-27-…json). */
    public static final String EXCEPTION = "EdrakQi may send that statement alone to the external advisor";
    /**
     * The sentence that lets a proposed statement be weighed, as Article 11 v3 words it
     * (docs/constitution/amendments/2026-11-02-…json; ADR-095 ruling 4).
     */
    public static final String PROPOSED_EXCEPTION = "EdrakQi may send it while it is still proposed";
    /**
     * The sentence that lets who meets a pain ({@code pain_version.felt_by}, as the agent recorded it) go with an
     * expert's statement, as a version of Article 11 after v3 would word it (the owner, 13 November 2026: "fix the
     * felt_by gap in the Helix prompts"; docs/constitution/amendments/2026-11-13-…json). A statement is often a
     * fragment of what was said, and its meaning lies in who meets it and how. Until the article in force carries this
     * sentence, an expert's statement still leaves alone.
     */
    public static final String FELT_BY_EXCEPTION = "EdrakQi may send with it who meets the pain, as recorded";

    /** The sessions an expert is heard in: Nawaar's (BUSINESS_AGENT) and every directed session (BAIP-001). */
    private static final String EXPERT_SESSIONS = """
            expert_sessions as (
                select a.id, a.public_id, a.sealed_artifact_id from agent_session a
                where a.agent_class = 'BUSINESS_AGENT'
                   or exists (select 1 from directed_session d where d.session_id = a.id)
            )
            """;

    /** Whether the pain {@code p} (one pain of a merge chain) was heard from an expert; reads {@code expert_sessions}. */
    private static final String HEARD_FROM_AN_EXPERT = """
            exists (select 1 from pain_observation o
                    where o.pain_id = p.id
                      and (o.agent_class = 'BUSINESS_AGENT'
                           or exists (select 1 from expert_sessions s where s.public_id = o.session_public_id)))
               or exists (select 1 from pain_version v join expert_sessions s on s.public_id = v.origin_ref
                          where v.pain_id = p.id)
               or exists (select 1 from object_source_ref r join source_fragment f on f.id = r.source_fragment_id
                          join expert_sessions s on s.sealed_artifact_id = f.source_artifact_id
                          where r.object_type = 'PAIN_VERSION' and r.object_public_id = p.public_id)
            """;

    /** Each pain's merge chain, from the pains asked about down to every pain merged into them; a cycle ends it. */
    static final String MEMBERS = """
            with recursive members(asked, pain_id) as (
                select p.public_id, p.id from pain p where p.public_id = any(?)
                union
                select m.asked, c.id from members m join pain c on c.merged_into = m.pain_id
            ), """ + EXPERT_SESSIONS;

    /**
     * A {@code with} clause naming {@code expert_pain(id)}: every live pain (neither merged nor archived) an expert was
     * heard on, by the class comment's definition, for a query over all pains at once (the weighing of an expert's
     * proposed statements, ADR-090 amendment 1). Follow it with the query that reads {@code expert_pain}.
     */
    public static final String EXPERT_PAINS = """
            with recursive members(asked, pain_id) as (
                select p.id, p.id from pain p where p.merged_into is null and p.archived_at is null
                union
                select m.asked, c.id from members m join pain c on c.merged_into = m.pain_id
            ), """ + EXPERT_SESSIONS + """
            , expert_pain(id) as (
                select distinct m.asked from members m join pain p on p.id = m.pain_id
                where""" + " " + HEARD_FROM_AN_EXPERT + """
            )
            """;

    private final JdbcTemplate jdbc;
    private final ConstitutionInForce inForce;

    public AdvisorDisclosure(JdbcTemplate jdbc, ConstitutionInForce inForce) {
        this.jdbc = jdbc;
        this.inForce = inForce;
    }

    /** Article 11's wording in force, if any. */
    private String article() {
        return inForce.ofCode(PRINCIPLE).map(ConstitutionVersion::getInterpretation).orElse(null);
    }

    /** Whether the Article 11 in force carries the amendment (see the class comment). */
    public boolean amended() {
        return carriesException(article());
    }

    /**
     * Whether the Article 11 in force also lets an expert's statement be weighed while it is still proposed (ADR-095
     * ruling 4): it carries both the exception's sentence and {@value #PROPOSED_EXCEPTION}.
     */
    public boolean amendedForProposed() {
        return carriesProposedException(article());
    }

    /** Whether an article's wording carries the exception's sentence, in the citation matcher's normal form. */
    public static boolean carriesException(String interpretation) {
        return carries(interpretation, EXCEPTION);
    }

    /** Whether an article's wording carries the exception and lets it apply to a proposed statement. */
    public static boolean carriesProposedException(String interpretation) {
        return carriesException(interpretation) && carries(interpretation, PROPOSED_EXCEPTION);
    }

    /** Whether an article's wording carries the exception and lets who meets the pain go with the statement. */
    public static boolean carriesFeltByException(String interpretation) {
        return carriesException(interpretation) && carries(interpretation, FELT_BY_EXCEPTION);
    }

    /**
     * Whether who meets the pain ({@code felt_by}) may go with its statement to the external advisor now: always for a
     * pain no expert spoke to, as its statement does; for an expert's pain only while the Article 11 in force carries
     * {@value #FELT_BY_EXCEPTION}. Asked apart from whether the statement may go, and only once it may: it never lets
     * a statement go that {@link #mayBeWeighed} holds back.
     */
    public boolean mayDescribeWhoMeetsIt(String painRef) {
        if (!expertOrigin(painRef)) {
            return true;
        }
        return carriesFeltByException(article());
    }

    private static boolean carries(String interpretation, String sentence) {
        return interpretation != null
                && CitationService.normalise(interpretation).contains(CitationService.normalise(sentence));
    }

    /** The pains of {@code painRefs} an expert was heard on (see the class comment). */
    public Set<String> expertOrigin(Collection<String> painRefs) {
        if (painRefs == null || painRefs.isEmpty()) {
            return Set.of();
        }
        return new LinkedHashSet<>(jdbc.queryForList(MEMBERS + """
                select distinct m.asked from members m join pain p on p.id = m.pain_id
                where""" + " " + HEARD_FROM_AN_EXPERT, String.class, (Object) painRefs.toArray(String[]::new)));
    }

    public boolean expertOrigin(String painRef) {
        return !expertOrigin(List.of(painRef)).isEmpty();
    }

    /**
     * Whether the statement of {@code painRef} may go to the external advisor now: always for a pain no expert spoke
     * to; for an expert's pain only when the version sent is CONFIRMED and the confirmed Article 11 carries the
     * amendment.
     *
     * <p>The owner's ruling Q4 (11 November 2026, ADR-103 amendment 2): a pain confirmed on Helix's delegated weighing
     * counts as CONFIRMED here, as one a person or a domain expert confirmed. It stays recorded {@code HELIX_WEIGHT},
     * never relabelled. Confirmation answers Article 11's question only: the classification ceiling, the allowance and
     * what else may leave are asked apart, and a confirmed pain above the ceiling still never leaves.
     *
     * @param confirmed whether the version that would be sent is CONFIRMED (by a person, a domain expert or Helix's
     *                  delegated weighing)
     */
    public boolean mayGoToAdvisor(String painRef, boolean confirmed) {
        if (!expertOrigin(painRef)) {
            return true;
        }
        return confirmed && amended();
    }

    /**
     * Whether the statement of {@code painRef} may be sent to the external advisor to be weighed now (PAIN_WEIGHT):
     * as {@link #mayGoToAdvisor}, and besides, an expert's PROPOSED version while the Article 11 in force carries
     * {@value #PROPOSED_EXCEPTION} (ADR-095 ruling 4). Asked when the weighing is decided and again when it is sent.
     *
     * @param confirmed whether the version that would be sent is one a person confirmed
     */
    public boolean mayBeWeighed(String painRef, boolean confirmed) {
        if (!expertOrigin(painRef)) {
            return true;
        }
        return confirmed ? amended() : amendedForProposed();
    }

    /**
     * Of the pains given, each with whether the version whose statement would be sent is CONFIRMED, those whose
     * statement may go to the advisor now: one read for whom an expert spoke to, and the article read only if any.
     */
    public Set<String> mayGo(Map<String, Boolean> confirmedByRef) {
        var out = new LinkedHashSet<String>(confirmedByRef.keySet());
        var experts = expertOrigin(confirmedByRef.keySet());
        if (experts.isEmpty()) {
            return out;
        }
        var amended = amended();
        for (var ref : experts) {
            if (!amended || !Boolean.TRUE.equals(confirmedByRef.get(ref))) {
                out.remove(ref);
            }
        }
        return out;
    }

    /** Of {@code painRefs}, those whose confirmed statement may go to the advisor now. */
    public Set<String> mayGoConfirmed(Collection<String> painRefs) {
        var out = new LinkedHashSet<String>(painRefs);
        var experts = expertOrigin(painRefs);
        if (!experts.isEmpty() && !amended()) {
            out.removeAll(experts);
        }
        return out;
    }
}
