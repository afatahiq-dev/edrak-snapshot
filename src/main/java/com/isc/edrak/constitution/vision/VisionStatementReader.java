package com.isc.edrak.constitution.vision;

import java.util.Collection;
import java.util.List;

/**
 * Higher management's vision, held as governed principles in the {@code vision} scope and confirmed by an executive
 * (ADR-068). Only CONFIRMED statements are ever read.
 */
public interface VisionStatementReader {

    /** The confirmed statements that apply to any of these domain codes, or to every area ({@code *}). */
    List<VisionStatement> confirmedApplyingTo(Collection<String> domainCodes);

    /**
     * @param code          the principle code, e.g. {@code vision-mobile-first}; evidence addresses it with the
     *                      concept code {@code vision:<code>}
     * @param version       the confirmed version
     * @param statement     the statement as management wrote it
     * @param normativeTest the rule-checkable test the statement is held to
     * @param areas         the domain codes it applies to; {@code *} for all
     * @param classification its confirmed version's classification; INTERNAL when it carries none. A reader sees the
     *                      text only within their clearance, and it is sent to a model only within the advice ceiling
     * @param expectsFacets the ECD-001 facet codes the addressing evidence must carry besides {@code vision:<code>}
     *                      (vision statements §5, condition 3); empty when the statement names none
     */
    record VisionStatement(String code, int version, String statement, String normativeTest, List<String> areas,
                           com.isc.edrak.common.Classification classification, List<String> expectsFacets) {
        public static final String TAG_PREFIX = "vision:";

        public VisionStatement {
            classification = classification == null ? com.isc.edrak.common.Classification.INTERNAL : classification;
            expectsFacets = expectsFacets == null ? List.of() : List.copyOf(expectsFacets);
        }

        /** A statement that names no expected facets. */
        public VisionStatement(String code, int version, String statement, String normativeTest, List<String> areas,
                               com.isc.edrak.common.Classification classification) {
            this(code, version, statement, normativeTest, areas, classification, null);
        }

        /** A statement with no classification of its own: INTERNAL. */
        public VisionStatement(String code, int version, String statement, String normativeTest, List<String> areas) {
            this(code, version, statement, normativeTest, areas, null);
        }

        public String tag() {
            return TAG_PREFIX + code;
        }
    }
}
