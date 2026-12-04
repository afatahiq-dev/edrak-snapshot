package com.isc.edrak.mcp;

import com.isc.edrak.recall.RecallResponse;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Builds the context envelope of specification section 15.1.
 *
 * <p>The envelope is what the Hub carries between agents. It holds canonical
 * identities and versions, never content: section 15.1 asks for "references/
 * minimal context rather than blindly copying large Edrak payloads into every
 * agent prompt".
 *
 * <p>That is not only a size argument. Content pasted into a prompt is a copy
 * that stops being checked — it survives supersession, it is not re-tested
 * against the reader's clearance when a conversation is replayed or handed to
 * another agent, and nothing in it says which version it was. A reference
 * resolves through the gates every time it is used.
 */
@Service
public class ContextEnvelopeService {

    /**
     * @param response the recall this context comes from
     * @param conversationId the Hub conversation, echoed back so the envelope
     *                       can be correlated with the exchange that produced it
     */
    public ContextEnvelope envelopeFor(RecallResponse response, String conversationId,
                                       String intent, String domain) {
        var references = response.knowledge().stream()
                .map(knowledge -> new ContextEnvelope.Reference(
                        knowledge.canonicalPublicId(),
                        knowledge.version(),
                        knowledge.title(),
                        knowledge.classification(),
                        knowledge.authorityLevel()))
                .toList();

        var grounding = response.grounding().stream()
                .map(entry -> new ContextEnvelope.GroundingVersion(
                        entry.objectId(),
                        entry.publicId(),
                        entry.version(),
                        contentHashOf(response, entry.publicId()),
                        entry.sourceFragmentIds()))
                .toList();

        return new ContextEnvelope(
                conversationId,
                intent,
                domain,
                new ContextEnvelope.EdrakContext(
                        // Constitution principles are governed objects from M9.
                        List.of(),
                        references,
                        List.of(),
                        List.of(),
                        // Constraints share the reference shape; until the
                        // policy model exists they are the same governed
                        // knowledge, surfaced under the name section 15.1 uses.
                        references,
                        List.of(),
                        List.of(),
                        grounding));
    }

    private String contentHashOf(RecallResponse response, String publicId) {
        return response.knowledge().stream()
                .filter(knowledge -> knowledge.canonicalPublicId().equals(publicId))
                .map(RecallResponse.RecalledKnowledge::contentHash)
                .findFirst()
                .orElse(null);
    }
}
