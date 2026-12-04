-- ADR-036: a conversation is a source. The same provenance shape documents
-- already have — an immutable hashed artifact, immutable fragments that are
-- locators into it, institutional objects that cite fragments — extended to
-- what people tell the agent.
--
-- Six invariants, from the ruling of 2026-09-12:
--   1. a conversation is a first-class source_artifact; a statement is a source_fragment
--   2. a fragment holds a source utterance, never agent interpretation
--   3. institutional provenance exposes the speaker's function; accountable
--      identity lives only in the restricted audit plane (speaker_principal_ref)
--   4. fragments are immutable locators anchored to the immutable hashed transcript
--   5. KN/EXP/DEC/LRN (and PAT/ASM/PRN where a chain exists) cite fragments; the
--      model permits assertion -> fragment provenance (object_source_ref.assertion)
--      even where the tools expose object-level citation first
--   6. conversation artifacts and fragments are evidence only: never recalled
--      semantically, never authority, never promoted

ALTER TABLE source_artifact
    ADD COLUMN kind                  VARCHAR(16)  NOT NULL DEFAULT 'DOCUMENT',
    ADD COLUMN session_id            VARCHAR(160),
    ADD COLUMN started_at            TIMESTAMPTZ,
    ADD COLUMN closed_at             TIMESTAMPTZ,
    ADD COLUMN agent_identity        VARCHAR(160),
    ADD COLUMN participant_functions TEXT[]       NOT NULL DEFAULT '{}',
    ADD COLUMN protocol_version      VARCHAR(64);
ALTER TABLE source_artifact
    ADD CONSTRAINT ck_source_artifact_kind CHECK (kind IN ('DOCUMENT', 'CONVERSATION'));
CREATE UNIQUE INDEX ux_source_artifact_session ON source_artifact (session_id) WHERE session_id IS NOT NULL;

-- A statement: sequence within the transcript, who said it (function for
-- institutional provenance; principal reference for the restricted audit
-- plane only), and when.
ALTER TABLE source_fragment
    ADD COLUMN sequence              INTEGER,
    ADD COLUMN speaker_function      VARCHAR(64),
    ADD COLUMN speaker_principal_ref VARCHAR(160),
    ADD COLUMN spoken_at             TIMESTAMPTZ;

-- Citations from any governed object to the evidence it rests on. Knowledge
-- keeps knowledge_version_source_ref for the fragments it cites by id; this
-- table carries citations for every object type and, when an agent cites by
-- verbatim quote during a session, the quote until the session is sealed and
-- the quote resolves to a fragment of the sealed transcript. `assertion` is
-- the assertion-level hook the ruling required the model to permit: null
-- means "the object", a value names the assertion within it
-- (e.g. precondition:2, intent, decision, statement).
CREATE TABLE object_source_ref (
    id                 UUID         PRIMARY KEY,
    object_type        VARCHAR(32)  NOT NULL,
    object_id          UUID         NOT NULL,
    object_public_id   VARCHAR(32)  NOT NULL,
    object_version     BIGINT,
    source_fragment_id UUID         REFERENCES source_fragment (id),
    quote              TEXT,
    assertion          VARCHAR(160),
    created_by         VARCHAR(160) NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL,
    resolved_at        TIMESTAMPTZ,
    unresolved_reason  TEXT,
    CONSTRAINT ck_object_source_ref_evidence CHECK (source_fragment_id IS NOT NULL OR quote IS NOT NULL)
);
CREATE INDEX ix_object_source_ref_object ON object_source_ref (object_type, object_id);
CREATE INDEX ix_object_source_ref_pending ON object_source_ref (created_by) WHERE source_fragment_id IS NULL;
