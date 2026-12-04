package com.isc.edrak.mcp;

import java.util.List;

/**
 * The context envelope of specification section 15.1.
 *
 * <p>References, not payloads. Section 15.1 is explicit: "The Hub should carry
 * references/minimal context rather than blindly copying large Edrak payloads
 * into every agent prompt." Copying content into a prompt makes the prompt the
 * memory — it goes stale the moment knowledge is superseded, it cannot be
 * re-checked against authorization when the conversation is replayed, and it
 * grows without limit as a conversation continues.
 *
 * <p>Every reference carries a canonical identity and version, so an agent that
 * wants the content fetches it and gets what is true now, together with the
 * gates that decide whether it may still see it.
 *
 * @param conversationId the Hub conversation this context belongs to
 * @param intent         what the conversation is trying to achieve
 * @param domain         the domain in scope
 * @param edrakContext   the references themselves
 */
public record ContextEnvelope(String conversationId, String intent, String domain,
                              EdrakContext edrakContext) {

    /**
     * Section 15.1's inner object. The reference lists that have no model behind
     * them yet — experiences, patterns, decisions, learnings — are present and
     * empty, so a Hub written against this envelope does not change shape when
     * M7 to M10 fill them.
     *
     * @param constitution      applicable Constitution principles (M9)
     * @param knowledgeRefs     canonical knowledge this conversation may rely on
     * @param experienceRefs    reserved for M7
     * @param patternRefs       reserved for M7
     * @param constraints       rules governing the domain
     * @param decisionRefs      reserved for M7
     * @param learningRefs      reserved for M10
     * @param groundingVersions exactly which versions the references resolve to,
     *                          so a later reader can tell what was in force when
     *                          the conversation happened
     */
    public record EdrakContext(
            List<String> constitution,
            List<Reference> knowledgeRefs,
            List<Reference> experienceRefs,
            List<Reference> patternRefs,
            List<Reference> constraints,
            List<Reference> decisionRefs,
            List<Reference> learningRefs,
            List<GroundingVersion> groundingVersions) {
    }

    /**
     * @param authorityLevel included because an agent weighing two references
     *                       needs to know which one an authority stood behind
     */
    public record Reference(String canonicalPublicId, long version, String title,
                            String classification, int authorityLevel) {
    }

    /** @param sourceFragmentIds the evidence behind this version */
    public record GroundingVersion(String canonicalObjectId, String canonicalPublicId,
                                   long version, String contentHash,
                                   List<String> sourceFragmentIds) {
    }
}
