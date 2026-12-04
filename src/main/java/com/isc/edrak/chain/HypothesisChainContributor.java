package com.isc.edrak.chain;

import com.isc.edrak.hypothesis.PainHypotheses;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A pain's competing hypotheses in the chain (ADR-102 part C; V164): one {@link #HYPOTHESIS_SET} link per snapshot
 * ({@code HYP-}) of the experience's pains, caused by what changed the set — a suggestion checked, a stance recorded or
 * validated, a pain version, the answer that closed a suggestion — and by the snapshot before it. The INVESTIGATE move
 * chosen from a snapshot names it among its causes (the session contributor's {@code MOVE}). Summaries are codes:
 * the pain version, how many hypotheses, the understanding, the leader and its standing, the question it sets.
 */
@Component
@Order(26)
public class HypothesisChainContributor implements ManufacturingChainContributor {

    /** ADR-102 part C: a pain's hypothesis set, re-weighed. */
    public static final String HYPOTHESIS_SET = "HYPOTHESIS_SET";

    private static final Pattern HYP = Pattern.compile("^HYP-[0-9]{8}$");

    private final PainHypotheses hypotheses;
    private final JdbcTemplate jdbc;

    public HypothesisChainContributor(PainHypotheses hypotheses, JdbcTemplate jdbc) {
        this.hypotheses = hypotheses;
        this.jdbc = jdbc;
    }

    @Override
    public List<ChainLink> links(ChainSubject subject) {
        var out = new ArrayList<ChainLink>();
        for (var s : hypotheses.ofPains(subject.pains())) {
            var causes = new ArrayList<>(s.causedBy());
            if (s.previousRef() != null) {
                causes.add(s.previousRef());
            }
            out.add(new ChainLink(s.createdAt(), HYPOTHESIS_SET, s.ref(), null, summary(s), causes, s.sessionRef(),
                    null, "EDRAKQI", s.ceiling()));
        }
        return out;
    }

    /** {@code PAIN-… v1 · 3 hypotheses · UNDECIDED · lead SUG-… 1 · asks SUG-…/ADVISORY}: codes only. */
    static String summary(PainHypotheses.HypothesisSnapshot s) {
        var lead = s.hypotheses().stream()
                .filter(h -> !Boolean.FALSE.equals(h.get("live")) && !"SUPERSEDED".equals(h.get("state")))
                .max(java.util.Comparator.comparingInt(h -> number(h.get("standing"))))
                .orElse(null);
        var question = s.questions().isEmpty() || "ESTABLISHED".equals(s.understanding()) ? null
                : s.questions().getFirst();
        return s.painRef() + " v" + s.painVersion() + " · " + s.hypotheses().size() + " hypotheses · "
                + s.understanding()
                + (s.established() == null ? "" : " " + s.established())
                + (lead == null ? "" : " · lead " + lead.get("ref") + " " + number(lead.get("standing")))
                + (question == null ? "" : " · asks " + question.get("about") + "/" + question.get("focus"));
    }

    private static int number(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }

    @Override
    public boolean resolves(String cause) {
        if (cause == null || !HYP.matcher(cause).matches()) {
            return false;
        }
        var n = jdbc.queryForObject("select count(*) from pain_hypothesis_set where public_id = ?", Long.class, cause);
        return n != null && n > 0;
    }
}
