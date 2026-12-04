-- Edrak V120: what the unrecorded-words check reads on every sync is read by
-- index (ADR-079 part 5).
--
-- Every sync works out its next move, and PROPOSE_UNRECORDED asks
-- UnrecordedWordsPrompt.stillUnproposed which words the session's proposals
-- already hold. Since ADR-079 part 5 that read also takes the knowledge and
-- experiences the session's agent proposed: tied to the session by
-- tool_invocation.session_public_id, their quotes by
-- object_source_ref.object_public_id, and knowledge by
-- knowledge_version.origin_ref. None of those columns had an index, so each
-- sync scanned the three tables. At production's size (about 1,000 sessions
-- and 35,000 turns) the scans are small but grow with every proposal, on the
-- sync's 50 ms budget. solution_version.session_ref and
-- transaction_pattern_version.origin_ref are read on the same path, by the
-- marker that tells whether anything was proposed since the words were last
-- read.
--
-- Plain CREATE INDEX: the tables are small enough that the brief lock does not
-- matter, and Flyway runs this in its transaction. IF NOT EXISTS so a hand-made
-- index of the same name is kept.
--
-- Numbered V120: V116 is the highest applied in production; V117 to V119 are
-- the other parts of ADR-079 landing alongside.

CREATE INDEX IF NOT EXISTS ix_tool_invocation_session ON tool_invocation (session_public_id, tool_name)
    WHERE session_public_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS ix_object_source_ref_public_id ON object_source_ref (object_public_id);

CREATE INDEX IF NOT EXISTS ix_knowledge_version_origin_ref ON knowledge_version (origin_ref)
    WHERE origin_ref IS NOT NULL;

CREATE INDEX IF NOT EXISTS ix_solution_version_session_ref ON solution_version (session_ref)
    WHERE session_ref IS NOT NULL;

CREATE INDEX IF NOT EXISTS ix_transaction_pattern_version_origin_ref ON transaction_pattern_version (origin_ref)
    WHERE origin_ref IS NOT NULL;
