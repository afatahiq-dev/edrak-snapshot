-- Edrak V160: a conversation's reaffirmations are found by its id (ADR-100 part B; review of round two, N2).
--
-- MoveRetirement reads, on a business agent's sync, the pain_reaffirmation rows recorded from that conversation
-- (WHERE session_public_id = ?) to retire the INVESTIGATE move an expert's answer settled. V158 indexed the pain and
-- the contest but not the conversation, so every such sync would scan the table. pain_version_cause has had the same
-- index since V158 (ix_pain_version_cause_session); this is its twin.

CREATE INDEX ix_pain_reaffirmation_session ON pain_reaffirmation (session_public_id);
