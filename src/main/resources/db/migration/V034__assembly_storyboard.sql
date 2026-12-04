-- How an assembly is shown to a person: for each step, who acts, in which
-- chapter, and the action in one sentence. Presentation beside the EAL, never
-- inside it - the EAL stays the canonical, validated document.
CREATE TABLE assembly_storyboard (
    assembly_public_id VARCHAR(32) NOT NULL,
    version            BIGINT      NOT NULL,
    storyboard         JSONB       NOT NULL,
    created_by         VARCHAR(255) NOT NULL,
    created_at         TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (assembly_public_id, version)
);
