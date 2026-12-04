-- Edrak V159: an outcome is bound to the pain version it relieves, and an experience's design alternatives are
-- compared on the record (audit round two, the manufacturing chain, part C; ADR-100 part C).
--
-- Architecture's required demonstration, step 7: "EdrakQi develops the desired human outcome and compares
-- experience-design alternatives"; and the acceptance principle: new evidence must be able to change the pain
-- understanding AND ultimately the resulting experience design. Until now an outcome (OUT-) was bound to areas only,
-- and nothing held the design options of an experience side by side: "alternatives" were the confirmed decisions and
-- the rejected assembly versions.
--
--   1. outcome_pain_link (OPL-): "this outcome is the human outcome that relieves this pain, as worded in version n".
--      Proposed by EdrakQi or an agent or a person (edrak.propose), confirmed or rejected by a person with authority
--      over the pain's area, never their own proposal. The area binding of the outcome stays as it is. One live link
--      (PROPOSED or CONFIRMED) per outcome, pain and pain version: a new wording of the pain is a new link.
--
--   2. design_alternative (DAL-): one named design option for an experience, what outcome it targets, the records it
--      rests on (SOL-, TXP-, ASM-), the capabilities it needs (each marked registered or not), and what caused it
--      (SUG- ALTERNATIVE suggestions, PRA-/PAIN- versions, KN-, CHA-), as text refs. PROPOSED -> CHOSEN | SET_ASIDE by a
--      person with a reason; WITHDRAWN only by the one who drafted it, while still PROPOSED (EdrakQi takes back its
--      own stale drafts). At most one CHOSEN per experience.
--
--   3. design_alternative_comparison: append-only. Each comparison of an alternative is a row of its own (round 1,
--      2, ...): which confirmed pain version it answers, which facets it covers and leaves open, the gaps it would
--      create, the constitutional requirements it touches, and what caused this comparison. A re-comparison after new
--      evidence (a new pain version in force) is a new row, never an overwrite.

CREATE SEQUENCE outcome_pain_link_public_id_seq START 1;
CREATE SEQUENCE design_alternative_public_id_seq START 1;

CREATE TABLE outcome_pain_link (
    id                 UUID          PRIMARY KEY,
    public_id          VARCHAR(32)   NOT NULL,
    outcome_id         UUID          NOT NULL REFERENCES outcome_definition (id),
    outcome_public_id  VARCHAR(32)   NOT NULL,
    pain_id            UUID          NOT NULL REFERENCES pain (id),
    pain_public_id     VARCHAR(32)   NOT NULL,
    pain_version       BIGINT        NOT NULL,
    -- The pain's area: whose authority confirms the link.
    area_code          VARCHAR(64)   NOT NULL,
    -- What is true for the person when this pain is gone, as the proposer says it.
    statement          TEXT          NOT NULL,
    state              VARCHAR(16)   NOT NULL,
    proposed_by        VARCHAR(160)  NOT NULL,
    proposed_by_type   VARCHAR(16)   NOT NULL,
    proposed_at        TIMESTAMPTZ   NOT NULL,
    decided_by         VARCHAR(160),
    decided_by_function VARCHAR(64),
    decided_at         TIMESTAMPTZ,
    decision_reason    TEXT,
    caused_by          TEXT[]        NOT NULL DEFAULT '{}',
    CONSTRAINT uq_outcome_pain_link_public_id UNIQUE (public_id),
    CONSTRAINT ck_outcome_pain_link_public_id CHECK (public_id ~ '^OPL-[0-9]{8}$'),
    CONSTRAINT ck_outcome_pain_link_state CHECK (state IN ('PROPOSED', 'CONFIRMED', 'REJECTED')),
    CONSTRAINT ck_outcome_pain_link_proposer CHECK (proposed_by_type IN ('HUMAN', 'AGENT', 'SYSTEM')),
    CONSTRAINT ck_outcome_pain_link_version CHECK (pain_version >= 1),
    CONSTRAINT ck_outcome_pain_link_decided CHECK (
        (state = 'PROPOSED' AND decided_by IS NULL AND decided_at IS NULL)
        OR (state <> 'PROPOSED' AND decided_by IS NOT NULL AND decided_at IS NOT NULL
            AND decision_reason IS NOT NULL AND length(btrim(decision_reason)) > 0)),
    CONSTRAINT ck_outcome_pain_link_caused_by CHECK (
        array_to_string(caused_by, ',') ~ '^([A-Z]{2,4}-[0-9]{8}(,|$))*$')
);

CREATE UNIQUE INDEX uq_outcome_pain_link_live ON outcome_pain_link (outcome_id, pain_id, pain_version)
    WHERE state IN ('PROPOSED', 'CONFIRMED');
CREATE INDEX ix_outcome_pain_link_pain ON outcome_pain_link (pain_public_id, pain_version);

COMMENT ON TABLE outcome_pain_link IS
    'V159: the human outcome (OUT-) that relieves one pain as worded in one version; a person confirms it.';

CREATE TABLE design_alternative (
    id                 UUID          PRIMARY KEY,
    public_id          VARCHAR(32)   NOT NULL,
    experience_id      UUID          NOT NULL REFERENCES experience (id),
    experience_ref     VARCHAR(32)   NOT NULL,
    -- What the option is called and what it does, in a sentence or two.
    name               TEXT          NOT NULL,
    description        TEXT          NOT NULL,
    -- Where the option comes from: the journey as drawn, a confirmed solution, an alternative Helix offered, a person.
    basis              VARCHAR(32)   NOT NULL,
    -- What the option is known by among the experience's live alternatives (e.g. "ASM-00000012 v1", "SOL-00000004",
    -- "SUG-00000931"): the drafter never files two live alternatives on one basis.
    basis_key          VARCHAR(64)   NOT NULL,
    -- The outcome it targets: an OUT- when one is linked to the pain, and the words always.
    outcome_ref        VARCHAR(32),
    outcome_text       TEXT,
    -- The PAIN- it answers.
    pain_ref           VARCHAR(32),
    rests_on           TEXT[]        NOT NULL DEFAULT '{}',
    -- [{"ref": "...", "registered": true|false}]
    capabilities       JSONB         NOT NULL DEFAULT '[]',
    caused_by          TEXT[]        NOT NULL DEFAULT '{}',
    area_codes         TEXT[]        NOT NULL,
    classification     VARCHAR(32)   NOT NULL,
    state              VARCHAR(16)   NOT NULL,
    proposed_by        VARCHAR(160)  NOT NULL,
    proposed_by_type   VARCHAR(16)   NOT NULL,
    proposed_at        TIMESTAMPTZ   NOT NULL,
    decided_by         VARCHAR(160),
    decided_by_function VARCHAR(64),
    decided_at         TIMESTAMPTZ,
    decision_reason    TEXT,
    -- The decision record (DEC-) a choice was recorded as.
    decision_ref       VARCHAR(32),
    CONSTRAINT uq_design_alternative_public_id UNIQUE (public_id),
    CONSTRAINT ck_design_alternative_public_id CHECK (public_id ~ '^DAL-[0-9]{8}$'),
    CONSTRAINT ck_design_alternative_basis CHECK (basis IN ('ASSEMBLY', 'SOLUTION', 'HELIX_ALTERNATIVE', 'PERSON')),
    CONSTRAINT ck_design_alternative_state CHECK (state IN ('PROPOSED', 'CHOSEN', 'SET_ASIDE', 'WITHDRAWN')),
    CONSTRAINT ck_design_alternative_proposer CHECK (proposed_by_type IN ('HUMAN', 'AGENT', 'SYSTEM')),
    CONSTRAINT ck_design_alternative_classification CHECK (
        classification IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED')),
    CONSTRAINT ck_design_alternative_decided CHECK (
        (state = 'PROPOSED' AND decided_by IS NULL AND decided_at IS NULL)
        OR (state <> 'PROPOSED' AND decided_by IS NOT NULL AND decided_at IS NOT NULL
            AND decision_reason IS NOT NULL AND length(btrim(decision_reason)) > 0)),
    CONSTRAINT ck_design_alternative_caused_by CHECK (
        array_to_string(caused_by, ',') ~ '^([A-Z]{2,4}-[0-9]{8}(,|$))*$')
);

CREATE UNIQUE INDEX uq_design_alternative_live_basis ON design_alternative (experience_id, basis_key)
    WHERE state IN ('PROPOSED', 'CHOSEN');
CREATE UNIQUE INDEX uq_design_alternative_one_chosen ON design_alternative (experience_id)
    WHERE state = 'CHOSEN';
CREATE INDEX ix_design_alternative_experience ON design_alternative (experience_ref, state);
CREATE INDEX ix_design_alternative_areas ON design_alternative USING GIN (area_codes);

COMMENT ON TABLE design_alternative IS
    'V159: one design option for an experience (DAL-); a person chooses it or sets it aside, with a reason.';

CREATE TABLE design_alternative_comparison (
    id                 UUID          PRIMARY KEY,
    alternative_id     UUID          NOT NULL REFERENCES design_alternative (id),
    round              INTEGER       NOT NULL,
    -- The confirmed pain version the option answers at this comparison; null when the pain has none confirmed.
    pain_ref           VARCHAR(32),
    pain_version       BIGINT,
    -- The experience version it was compared against.
    experience_version BIGINT        NOT NULL,
    facets_covered     TEXT[]        NOT NULL DEFAULT '{}',
    facets_open        TEXT[]        NOT NULL DEFAULT '{}',
    -- [{"capability": "...", "standing": "GAP-..."|null}]: what would be declared a gap, and an open one it keeps.
    gaps               JSONB         NOT NULL DEFAULT '[]',
    -- [{"tag": "principle:...", "met": true|false}]
    constitutional     JSONB         NOT NULL DEFAULT '[]',
    summary            TEXT          NOT NULL,
    caused_by          TEXT[]        NOT NULL DEFAULT '{}',
    compared_by        VARCHAR(160)  NOT NULL,
    compared_at        TIMESTAMPTZ   NOT NULL,
    CONSTRAINT uq_design_alternative_comparison_round UNIQUE (alternative_id, round),
    CONSTRAINT ck_design_alternative_comparison_round CHECK (round >= 1),
    CONSTRAINT ck_design_alternative_comparison_caused_by CHECK (
        array_to_string(caused_by, ',') ~ '^([A-Z]{2,4}-[0-9]{8}(,|$))*$')
);

COMMENT ON TABLE design_alternative_comparison IS
    'V159: append-only; a re-comparison after new evidence is a new round, never an overwrite.';

CREATE TRIGGER trg_design_alternative_comparison_append_only
    BEFORE UPDATE OR DELETE ON design_alternative_comparison
    FOR EACH ROW EXECUTE FUNCTION edrak_refuse_mutation(
        'a comparison is what the record showed when it was made; a re-comparison after new evidence is a new round '
        '(V159). Compare again instead.');
