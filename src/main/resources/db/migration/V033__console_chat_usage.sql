-- What a conversation cost, in the model's own units: calls, cache writes,
-- folds, and which model - so the console can show the consumption per model
-- and the effect of the context budget (ADR-044).
ALTER TABLE console_chat
    ADD COLUMN model                 VARCHAR(80),
    ADD COLUMN calls                 INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN cache_creation_tokens BIGINT  NOT NULL DEFAULT 0,
    ADD COLUMN folds                 INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN last_context_tokens   BIGINT  NOT NULL DEFAULT 0;
