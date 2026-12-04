package com.isc.edrak.pain;

import com.isc.edrak.common.Classification;

import java.util.List;
import java.util.Locale;

/**
 * A proposed pain, or a new wording of one (ISC Ontology v1 §3, §4.1).
 *
 * <p>Identity is {@code statement} + {@code areaCode}. The statement is the
 * person's words, verbatim and in the language they were spoken: an agent
 * neither paraphrases nor translates it, and an Arabic and an English
 * statement of what may be one pain are two pains until a person merges them.
 * Leading and trailing whitespace is stripped; nothing else is touched.
 *
 * @param statement         the person's words (required)
 * @param statementLanguage BCP-47 tag: {@code ar}, {@code en}, {@code ar-IQ} (required)
 * @param areaCode          a confirmed governed domain code; its confirmer decides
 *                          the pain ({@code DomainGuard.requireGoverned})
 * @param personaCodes      who it is felt by, as governed personas; may be empty
 * @param feltBy            who feels it, in the person's own description; free text
 * @param classification    defaults to INTERNAL
 * @param origin            where it was proposed (required)
 * @param originRef         chat id / session id / review reference; required unless
 *                          {@link PainOrigin#SEED}
 * @param evidence          the citations; defaults to none
 */
public record ProposePainCommand(
        String statement,
        String statementLanguage,
        String areaCode,
        List<String> personaCodes,
        String feltBy,
        Classification classification,
        PainOrigin origin,
        String originRef,
        PainEvidence evidence) {

    public ProposePainCommand {
        if (statement == null || statement.isBlank()) {
            throw new IllegalArgumentException(
                    "A pain needs a statement in the person's words; it is half of what makes it this pain.");
        }
        if (statementLanguage == null || statementLanguage.isBlank()) {
            throw new IllegalArgumentException("A pain needs the language its statement was spoken in.");
        }
        if (areaCode == null || areaCode.isBlank()) {
            throw new IllegalArgumentException(
                    "A pain needs an area: it is the other half of its identity and names who confirms it.");
        }
        if (origin == null) {
            throw new IllegalArgumentException("A pain needs an origin.");
        }
        if (origin.requiresReference() && (originRef == null || originRef.isBlank())) {
            throw new IllegalArgumentException(
                    "A pain proposed from %s needs the reference of that place.".formatted(origin));
        }
        statement = statement.strip();
        statementLanguage = statementLanguage.strip();
        areaCode = areaCode.strip().toLowerCase(Locale.ROOT);
        personaCodes = personaCodes == null ? List.of() : List.copyOf(personaCodes);
        feltBy = feltBy == null || feltBy.isBlank() ? null : feltBy.strip();
        classification = classification == null ? Classification.INTERNAL : classification;
        originRef = originRef == null || originRef.isBlank() ? null : originRef.strip();
        evidence = evidence == null ? PainEvidence.NONE : evidence;
    }
}
