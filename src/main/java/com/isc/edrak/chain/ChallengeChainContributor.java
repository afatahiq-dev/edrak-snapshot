package com.isc.edrak.chain;

import com.isc.edrak.challenge.EvidenceStance;
import com.isc.edrak.challenge.EvidenceStances;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static com.isc.edrak.chain.Rows.array;
import static com.isc.edrak.chain.Rows.at;
import static com.isc.edrak.chain.Rows.classification;
import static com.isc.edrak.chain.Rows.lng;
import static com.isc.edrak.chain.Rows.str;

/**
 * EdrakQi's memory check of Helix's challenges in the chain (ADR-100 parts A and E; V157): one
 * {@link ChainLink#CHALLENGE_ASSESSMENT} per CHA- about one of the experience's pains or suggestions, caused by the
 * suggestion it checks (SUG-), the Helix ask it came from (ENR-) and the pain version it challenged
 * ({@code PAIN-…@n}). The INVESTIGATE move that puts it to the expert is the session contributor's {@code MOVE},
 * caused by the SUG- and this CHA-.
 *
 * <p>ADR-102 part B: the summary is the kind and what its evidence comes to, as codes — the validated tally (what may
 * be concluded) and the advisory one (a model's readings no person has decided), each as {@code C S I M}
 * (contradicting, supporting, inconclusive, missing; counted in item–hypothesis pairs). Each stance that says more
 * than "recall returned it" is its own {@link #EVIDENCE_STANCE} link ({@code EVS-}), caused by the CHA- and the record
 * it judges. Never Helix's words, never a record's text.
 */
@Component
@Order(25)
public class ChallengeChainContributor implements ManufacturingChainContributor {

    /** ADR-102 part B: the stance of one item toward one hypothesis, EVS-. */
    public static final String EVIDENCE_STANCE = "EVIDENCE_STANCE";

    private static final Pattern CHA = Pattern.compile("^CHA-[0-9]{8}$");
    private static final Pattern EVS = Pattern.compile("^EVS-[0-9]{8}$");
    private static final Pattern RECORD = Pattern.compile("^(KN|EXP)-[0-9]{8}$");

    private final JdbcTemplate jdbc;
    private final EvidenceStances stances;

    public ChallengeChainContributor(JdbcTemplate jdbc, EvidenceStances stances) {
        this.jdbc = jdbc;
        this.stances = stances;
    }

    @Override
    public List<ChainLink> links(ChainSubject subject) {
        var out = new ArrayList<ChainLink>();
        if (subject.pains().isEmpty() && subject.suggestions().isEmpty()) {
            return out;
        }
        var rows = jdbc.queryForList("""
                select public_id, suggestion_ref, suggestion_kind, enrichment_ref, pain_ref, pain_version, pain_state,
                       jsonb_array_length(facets_touched) as facets, contest_ref, classification, created_at
                  from challenge_assessment
                 where pain_ref = any(?) or suggestion_ref = any(?) or experience_ref = ?
                 order by created_at, public_id""",
                array(subject.pains()), array(subject.suggestions()), subject.experience());
        var held = stances.ofAssessments(rows.stream().map(r -> str(r, "public_id")).toList());
        for (var r : rows) {
            var cha = str(r, "public_id");
            var causes = new ArrayList<String>();
            causes.add(str(r, "suggestion_ref"));
            if (r.get("enrichment_ref") != null) {
                causes.add(str(r, "enrichment_ref"));
            }
            causes.add(ChainLink.pinned(str(r, "pain_ref"), lng(r, "pain_version")));
            var contest = str(r, "contest_ref");
            var mine = held.getOrDefault(cha, List.of());
            var evidence = EvidenceStances.Evidence.of(mine);
            out.add(new ChainLink(at(r, "created_at"), ChainLink.CHALLENGE_ASSESSMENT, cha, null,
                    str(r, "suggestion_kind") + " checked against memory · validated "
                            + evidence.validated().codes() + " · advisory " + evidence.advisory().codes() + " · "
                            + lng(r, "facets") + " facet(s) touched · " + str(r, "pain_ref") + " v"
                            + lng(r, "pain_version") + " " + str(r, "pain_state")
                            + (contest == null ? "" : " · opened " + contest),
                    causes, null, null, "EDRAKQI", classification(r, "classification")));
            for (var s : mine) {
                if (s.basis() == EvidenceStance.Basis.RULE && s.stance() == EvidenceStance.Stance.INCONCLUSIVE
                        && !s.disputedGround()) {
                    continue; // returned by recall and judged by nobody: the CHA- tally says so
                }
                // ADR-103 E (A-4): a record disputed elsewhere keeps its own link, naming the REL- it is disputed by.
                out.add(link(s));
            }
        }
        return out;
    }

    /** {@code SUPPORTING MODEL VALIDATED KN-… toward PAIN-… v1 · 0.82}: codes only. */
    private static ChainLink link(EvidenceStance s) {
        var causes = new ArrayList<String>();
        causes.add(s.assessmentRef());
        if (RECORD.matcher(s.itemRef()).matches()) {
            causes.add(s.itemRef());
        }
        var toward = s.towardRef().contains("@") ? s.towardRef().replace("@", " v") : s.towardRef();
        var at = s.validatedAt() != null && s.basis() != EvidenceStance.Basis.RULE ? s.validatedAt() : s.createdAt();
        var actor = switch (s.basis()) {
            case RULE -> "EDRAKQI";
            case MODEL -> s.validation() == EvidenceStance.Validation.ADVISORY ? "EDRAKQI" : "PERSON";
            case PERSON -> "PERSON";
        };
        return new ChainLink(at, EVIDENCE_STANCE, s.ref(), null, s.stance() + " " + s.basis() + " "
                + s.validation() + " " + (EvidenceStance.ITEM_FACET.equals(s.itemKind()) ? "facet " : "")
                + s.itemRef() + " toward " + toward + " · " + s.reason()
                + (s.confidence() == null ? "" : " · " + s.confidence())
                + (s.disputedGround() && s.provenance().get("relationships") instanceof List<?> rels
                && !rels.isEmpty() ? " · disputed elsewhere " + String.join(", ",
                rels.stream().map(String::valueOf).toList()) : ""),
                causes, null, null, actor, s.classification());
    }

    @Override
    public boolean resolves(String cause) {
        if (cause == null) {
            return false;
        }
        if (CHA.matcher(cause).matches()) {
            var n = jdbc.queryForObject("select count(*) from challenge_assessment where public_id = ?", Long.class,
                    cause);
            return n != null && n > 0;
        }
        if (EVS.matcher(cause).matches()) {
            var n = jdbc.queryForObject("select count(*) from evidence_stance where public_id = ?", Long.class, cause);
            return n != null && n > 0;
        }
        return false;
    }
}
