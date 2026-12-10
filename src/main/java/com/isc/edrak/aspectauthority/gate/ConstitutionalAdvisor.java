package com.isc.edrak.aspectauthority.gate;

import java.util.List;

/**
 * The model's advice to EdrakQi's constitutional gate (ADR-068). Advice may only block: the gate reads a BLOCKING
 * concern as a HOLD and never reads anything the model says as a pass. The gate asks only once every deterministic
 * check has passed.
 */
public interface ConstitutionalAdvisor {

    /** Never throws: a model that cannot be reached, times out or answers out of shape is {@link Advice#unavailable}. */
    Advice advise(Package experience);

    /**
     * What the model is shown: the experience as the record holds it, the principles it answers to, and the vision
     * statements that apply with their tests, and the design a person chose for it (ADR-102 A), so a concern is
     * about this realization and not only the experience in principle. Every string here is someone's words and is
     * passed as data.
     */
    record Package(String experienceRef, long version, String title, String humanOutcome, String businessOutcome,
                   List<String> journeySteps, List<FacetEvidence> facets, List<Principle> principles,
                   List<Vision> vision, com.isc.edrak.common.Classification classification, ChosenDesign design) {

        /**
         * A package whose classification is missing is held as CONFIDENTIAL, never assumed INTERNAL: it fails
         * closed, so no advising model outside ISC is shown it (C-10, the owner, 10 December 2026). The column it
         * is read from does not allow a missing value, so this only guards code that builds a package itself.
         */
        public Package {
            classification = classification == null ? com.isc.edrak.common.Classification.CONFIDENTIAL : classification;
        }

        public Package(String experienceRef, long version, String title, String humanOutcome, String businessOutcome,
                       List<String> journeySteps, List<FacetEvidence> facets, List<Principle> principles,
                       List<Vision> vision, com.isc.edrak.common.Classification classification) {
            this(experienceRef, version, title, humanOutcome, businessOutcome, journeySteps, facets, principles, vision,
                    classification, null);
        }

        /** The same package with the chosen design shown. */
        public Package withDesign(ChosenDesign chosen) {
            return new Package(experienceRef, version, title, humanOutcome, businessOutcome, journeySteps, facets,
                    principles, vision, classification, chosen);
        }

        public Package(String experienceRef, long version, String title, String humanOutcome, String businessOutcome,
                       List<String> journeySteps, List<FacetEvidence> facets, List<Principle> principles,
                       List<Vision> vision) {
            this(experienceRef, version, title, humanOutcome, businessOutcome, journeySteps, facets, principles, vision, null);
        }
    }

    record FacetEvidence(String facet, List<String> evidenceTitles) {
    }

    /**
     * The design a person chose, as its comparison round the gate judges has it: what it is, what it answers, what it
     * leaves open, the capabilities it would need that nobody registered, and the requirements it meets and does not.
     *
     * @param classification its own classification, held to the advice ceiling as the experience's is: the package
     *                       is never sent when either is above it
     * @param wordsWithheld  its name, description and comparison are not shown (EOC-001 Article 11: its pain was heard
     *                       from an expert); its refs and the round's facts are
     */
    record ChosenDesign(String ref, String name, String whatItIs, String basis, Integer round, Integer chosenOnRound,
                        String answersPain, List<String> facetsOpen, List<String> capabilityGaps,
                        List<String> requirementsMet, List<String> requirementsNotMet, String comparison,
                        com.isc.edrak.common.Classification classification, boolean wordsWithheld) {
    }

    /**
     * The most sensitive of what the package would carry: the experience and the chosen design. What is checked
     * against the advice ceiling before anything is sent.
     */
    static com.isc.edrak.common.Classification mostSensitive(Package p) {
        var c = p.classification();
        if (p.design() != null && p.design().classification() != null
                && p.design().classification().isAtLeastAsSensitiveAs(c)) {
            c = p.design().classification();
        }
        return c;
    }

    record Principle(String code, String title) {
    }

    record Vision(String code, String statement, String normativeTest) {
    }

    /**
     * @param available whether the model answered in shape
     * @param model     provider/model, when one answered
     * @param concerns  what it raised; empty when it raised nothing
     * @param why       why the advice is unavailable, when it is
     */
    record Advice(boolean available, String model, List<GateVerdict.Concern> concerns, String why) {

        public static Advice unavailable(String why) {
            return new Advice(false, null, List.of(), why);
        }

        public static Advice of(String model, List<GateVerdict.Concern> concerns) {
            return new Advice(true, model, List.copyOf(concerns), null);
        }
    }
}
