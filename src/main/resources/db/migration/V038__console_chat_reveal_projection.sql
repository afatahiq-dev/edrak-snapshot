-- What a conversation revealed and what it put on the record, as columns:
-- the review used to parse every conversation's whole history (and archive)
-- to find the reveals nobody recorded, on every list and on every opening
-- turn. Maintained at write time; backfilled once at startup for older rows.
ALTER TABLE console_chat ADD COLUMN last_reveal    JSONB;
ALTER TABLE console_chat ADD COLUMN produced_kinds TEXT[] NOT NULL DEFAULT '{}';
ALTER TABLE console_chat ADD COLUMN produced_ids   TEXT[] NOT NULL DEFAULT '{}';
CREATE INDEX ix_console_chat_produced_ids ON console_chat USING GIN (produced_ids);
CREATE INDEX ix_console_chat_reveals ON console_chat (opened_at DESC) WHERE last_reveal IS NOT NULL;
