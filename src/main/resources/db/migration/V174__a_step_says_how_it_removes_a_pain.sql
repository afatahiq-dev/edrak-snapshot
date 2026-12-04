-- ---------------------------------------------------------------------------
-- A design step says how it removes the pains it names (stage 2 of the
-- cognitive experience factory, the owner's goal of 11 November 2026, part D).
--
-- "A design step that claims to remove pain must explain its mechanism", and
-- intended removal, implemented intervention and measured reduction are not
-- the same. assembly_node.removes_pains (V173) holds the intention; this adds
-- the mechanism the author claims. Implementation is read from the build
-- request (BUILT, LIVE) and measurement from build_outcome (CONFIRMED); neither
-- is written here.
--
-- Nullable: every step before this (none on production names a pain) keeps
-- none, and the EAL parser requires it only of a step that names a pain.
-- ---------------------------------------------------------------------------

ALTER TABLE assembly_node ADD COLUMN removes_how TEXT;

ALTER TABLE assembly_node ADD CONSTRAINT ck_assembly_node_removes_how
    CHECK (removes_how IS NULL OR btrim(removes_how) <> '');

COMMENT ON COLUMN assembly_node.removes_how IS
    'How this step removes the pains in removes_pains, as its author claims: an intention, never a measurement '
    '(stage 2, V174).';
