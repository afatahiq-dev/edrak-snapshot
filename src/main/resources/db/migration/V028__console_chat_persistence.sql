-- A conversation at the console outlives the process and the browser tab.
-- One row per chat: the model's own history (so the next request continues
-- exactly where the last stopped), the transcript (what a person could seal
-- as a source), what the chat produced, and its counters. Written through
-- after every turn; read back when a chat is asked for and not in memory.
CREATE TABLE console_chat (
    id                      VARCHAR(64) PRIMARY KEY,
    opened_by               VARCHAR(255) NOT NULL,
    function                VARCHAR(64),
    purpose                 TEXT,
    opened_at               TIMESTAMPTZ NOT NULL,
    closed                  BOOLEAN NOT NULL DEFAULT FALSE,
    relationship_session_id VARCHAR(64),
    agent_subject           VARCHAR(255),
    agent_key_public_id     VARCHAR(64),
    statements              INTEGER NOT NULL DEFAULT 0,
    agent_turns             INTEGER NOT NULL DEFAULT 0,
    input_tokens            BIGINT NOT NULL DEFAULT 0,
    output_tokens           BIGINT NOT NULL DEFAULT 0,
    cache_read_tokens       BIGINT NOT NULL DEFAULT 0,
    history                 JSONB NOT NULL DEFAULT '[]'::jsonb,
    transcript              JSONB NOT NULL DEFAULT '[]'::jsonb,
    produced                JSONB NOT NULL DEFAULT '[]'::jsonb,
    updated_at              TIMESTAMPTZ NOT NULL
);
CREATE INDEX console_chat_opened_by ON console_chat (opened_by, opened_at DESC);
