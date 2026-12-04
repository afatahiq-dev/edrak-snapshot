-- The part of a conversation the model no longer sees verbatim - folded into a
-- structured state - is kept here whole, so the replay a person sees is still
-- the conversation as it happened.
ALTER TABLE console_chat ADD COLUMN history_archive JSONB NOT NULL DEFAULT '[]'::jsonb;
