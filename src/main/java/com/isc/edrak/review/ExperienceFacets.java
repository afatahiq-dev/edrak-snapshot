package com.isc.edrak.review;

import java.util.List;

/**
 * ECD-001 — the Experience Completeness Definition: what an experience must
 * cover before ISC calls it whole. Sixteen facets, in the Constitution's
 * order first (pain, outcome, personas, journey, capabilities, principles) and
 * then everything a person meets around the happy path: who pays and how ISC
 * lives, how money moves, what makes strangers trust, what happens when it
 * goes wrong, who bears each cost, whose data, who at ISC does what by hand,
 * how it learns, where it stops, and what law binds it.
 *
 * <p>The structural facets are read from the record's own fields. The others
 * are covered by a knowledge statement or a decision filed for the experience
 * and tagged with the facet — {@code facet:<code>} among a knowledge entry's
 * concept codes (with {@code experience:EXP-…} to bind it), or the same token
 * in a decision's text. EdrakQi asks the facet's question until the record
 * answers it; a person confirms the answer.
 *
 * <p>The governed records behind an experience answer too (19 October 2026,
 * the line's rehearsal): a confirmed pain it was composed from or is felt in
 * covers {@code pain}; a confirmed transaction pattern covers
 * {@code business-model}, {@code money-flow}, {@code trust}, {@code dispute}
 * and {@code cost-owners} with its exchanges, money flow and settlement, trust
 * rules, dispute rules and risk carriers. A solution's steps and audience are
 * shown for {@code journey} and {@code personas}, which the record's own
 * fields still decide. See {@code RecordEvidence}.
 *
 * <p>ADR-087 (27 October 2026): {@code money-flow}, {@code trust} and
 * {@code dispute} are covered only by a confirmed transaction pattern linked
 * to the experience ({@link #PATTERN_ONLY}). Knowledge, a decision or an
 * answer brought back for them is shown beside it and no longer covers them:
 * how money moves, what makes strangers trust and what happens when it goes
 * wrong are the pattern's to say, and a person confirms the pattern.
 * {@code business-model} and {@code cost-owners} keep both sources, since how
 * ISC earns and who bears a failed hand-over are often settled outside it.
 */
public final class ExperienceFacets {

    public static final String TAG_PREFIX = "facet:";
    public static final String EXPERIENCE_TAG_PREFIX = "experience:";

    /** One facet: its code, what it covers, and the question EdrakQi asks when it is missing. */
    public record Facet(String code, String title, String covers, String question, boolean structural) {
    }

    public static final List<Facet> ALL = List.of(
            new Facet("pain", "The pain", "Whose pain, in their own words, on the record.",
                    "Whose pain is this, and in whose words is it on the record?", true),
            new Facet("outcome", "The outcome", "What is true for the person and for ISC when the pain is gone, and the metric that shows it.",
                    "What is true for the person when the pain is gone — and how would ISC measure it?", true),
            new Facet("personas", "Whom it serves", "Every persona that acts in it, defined and confirmed.",
                    "Who acts in this experience — every persona, by name?", true),
            new Facet("journey", "The journey", "Every interaction point start to finish, drawn as a blueprint within the interaction budget.",
                    "What does the person do, start to finish — each interaction point, and no more than needed?", true),
            new Facet("capabilities", "What it is made of", "The capabilities it composes, each identified in ISC's register or declared a gap.",
                    "Which capabilities perform each step, and which does ISC not hold yet?", true),
            new Facet("principles", "The Constitution", "The principles it answers to, and a clean critic.",
                    "Which of the Constitution's principles does it answer to?", true),
            new Facet("business-model", "The business model", "Who pays whom, for what, on what basis — and how ISC earns or sustains it.",
                    "Who pays whom, for what, and how does ISC earn or sustain this?", false),
            new Facet("money-flow", "How money moves", "When money is taken, where it is held, when it is released or refunded, and by which capability.",
                    "When is money taken, where is it held, and when is it released or refunded?", false),
            new Facet("trust", "Trust between strangers", "Identity, verification, condition checks, guarantees — what makes each side trust the other.",
                    "What makes each side trust the other — identity, verification, a check before hand-over, a guarantee?", false),
            new Facet("dispute", "When it goes wrong", "Damage, no-show, non-payment, misdescription — who decides, the remedies, the time limits.",
                    "What happens when it goes wrong — who decides, what are the remedies, and by when?", false),
            new Facet("cost-owners", "Who bears each cost", "Delivery, testing, returns, failures — every cost with an owner.",
                    "Who bears each cost — delivery, testing, returns, a failed hand-over?", false),
            new Facet("data-consent", "Whose data", "What is collected about whom, with what consent, kept how long, seen by whom.",
                    "What is collected about whom, with what consent, and for how long?", false),
            new Facet("operations", "Who does what by hand", "What ISC or a partner performs by hand, who answers the person, and where.",
                    "What does ISC or a partner do by hand, and who answers the person when they need help?", false),
            new Facet("feedback", "How it learns", "Ratings, voting, complaints — how the experience hears back and what changes because of it.",
                    "How does the experience hear back — ratings, voting, complaints — and what changes because of it?", false),
            new Facet("boundaries", "Where it stops", "What version one does not do, cancellation, the edge cases named and put aside.",
                    "What does version one not do — cancellation, the edge cases put aside on purpose?", false),
            new Facet("compliance", "What law binds it", "The regulation, licence or policy the experience must satisfy, and who checked.",
                    "Which regulation, licence or policy binds it, and who has checked?", false));

    /** ADR-087: the facets only a confirmed transaction pattern covers. */
    public static final List<String> PATTERN_ONLY = List.of("money-flow", "trust", "dispute");

    public static Facet byCode(String code) {
        return ALL.stream().filter(f -> f.code().equals(code)).findFirst().orElse(null);
    }

    public static String tag(String code) {
        return TAG_PREFIX + code;
    }

    private ExperienceFacets() {
    }
}
