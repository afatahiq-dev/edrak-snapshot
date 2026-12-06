-- Edrak V190: a statement a score joined to a pain can be split out by a person (mining checklist C-09).
--
-- C-09: a pain merges only on a person's confirmation, never on a similarity score. Merging two pains holds it
-- (PersistentPainRegister.merge: a person with authority, a reason, audited). But the intake records a person's words
-- as testimony on an existing pain when their wording overlaps it at or above edrak.pain.match-threshold (0.5), and no
-- person decides that the two sayings are one pain. On 6 Dec 2026 production held 200 such MATCHED observations, on
-- 80 pains, from 128 conversations.
--
-- Two remedies, in code: the agent may decline a match (distinctFrom) so the words are brought as a new pain; and a
-- person who may validate pains in the area splits a MATCHED observation out (ObservationSplits). A split proposes
-- the words as a pain of their own and moves the observation onto it (origin SPLIT), so every count reads it where
-- it now belongs; this table keeps each split, never rewritten. No existing row changes here.

ALTER TABLE pain_observation DROP CONSTRAINT ck_pain_observation_origin;
ALTER TABLE pain_observation ADD CONSTRAINT ck_pain_observation_origin
    CHECK (origin IN ('MATCHED', 'NEW', 'CORROBORATED', 'SPLIT'));

CREATE TABLE pain_observation_split (
    id                  UUID         PRIMARY KEY,
    observation_id      UUID         NOT NULL REFERENCES pain_observation (id),
    from_pain_public_id VARCHAR(16)  NOT NULL,
    from_pain_version   BIGINT       NOT NULL,
    into_pain_public_id VARCHAR(16)  NOT NULL,
    split_by            VARCHAR(255) NOT NULL,
    split_at            TIMESTAMPTZ  NOT NULL,
    reason              TEXT         NOT NULL,
    CONSTRAINT ck_pain_observation_split_reason CHECK (btrim(reason) <> ''),
    CONSTRAINT ck_pain_observation_split_pains CHECK (from_pain_public_id <> into_pain_public_id)
);

CREATE INDEX ix_pain_observation_split_from ON pain_observation_split (from_pain_public_id);
CREATE INDEX ix_pain_observation_split_into ON pain_observation_split (into_pain_public_id);

CREATE TRIGGER trg_pain_observation_split_append_only
    BEFORE UPDATE OR DELETE ON pain_observation_split
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation(
        'a split is the record of a person deciding two sayings are not one pain (C-09, V190).');

COMMENT ON TABLE pain_observation_split IS
    'A MATCHED observation a person split out of a pain into a pain of its own (V190, C-09). Append-only.';
