-- A capability's answer is evidence, with the identity of the thing that said it.
--
-- The owner's rule of 4 October 2026: inside the enterprise an authority may be
-- a human or "a capability built up and authorized -- AML and risk management
-- can be represented by a capability exposed through an MCP". EdrakQi can now
-- address a question to such a capability (V058). It could not accept the
-- answer as evidence of anything.
--
-- SourceKind held DOCUMENT and CONVERSATION. A machine's answer is neither: not
-- a span of a filed document, and not a speaker's statement in a sealed
-- transcript. So a capability's answer could be carried back and cited, and
-- every quote of it resolved to nothing -- the citation gate would find no
-- statement containing it and refuse the claim, correctly and uselessly, for
-- ever.
--
-- The asymmetry that makes this worth a kind of its own rather than pretending
-- a machine is a speaker: a conversation is sealed once, by a human validator,
-- and its statements are fixed from a hashed transcript. A capability answers
-- on demand, many times, and what identifies the answer is not who was in the
-- room but WHICH capability was called, through which endpoint and tool, and
-- when. Those are different facts and they are kept as different columns.
ALTER TABLE source_artifact
    DROP CONSTRAINT ck_source_artifact_kind;

ALTER TABLE source_artifact
    ADD CONSTRAINT ck_source_artifact_kind
        CHECK (kind IN ('DOCUMENT', 'CONVERSATION', 'CAPABILITY'));

ALTER TABLE source_artifact
    ADD COLUMN capability_registry_id VARCHAR(160),
    ADD COLUMN capability_endpoint    VARCHAR(160),
    ADD COLUMN capability_tool        VARCHAR(160),
    ADD COLUMN answered_at            TIMESTAMPTZ;

COMMENT ON COLUMN source_artifact.capability_registry_id IS
    'The capability that produced this answer, as ISC registers it (for example isc.aml.screen). The identity a validator weighs the answer by.';
COMMENT ON COLUMN source_artifact.capability_tool IS
    'The tool called on the endpoint. Which question was put matters as much as which capability answered it.';

-- The question is kept beside the answer. An answer read without the question
-- it answered is how a narrow machine result becomes a general claim.
ALTER TABLE source_fragment
    ADD COLUMN asked TEXT;

COMMENT ON COLUMN source_fragment.asked IS
    'For a capability answer, the question that produced this excerpt. Null for documents and conversations.';
