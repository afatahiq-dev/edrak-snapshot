-- What the console showed in another language, translated once and kept:
-- in Arabic mode every word a person reads is Iraqi Arabic, past
-- conversations included. Keyed by the source text's hash; never governed
-- content - a rendering of it.
CREATE TABLE console_translation (
    source_hash VARCHAR(64) NOT NULL,
    lang        VARCHAR(8)  NOT NULL,
    source      TEXT        NOT NULL,
    translated  TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (source_hash, lang)
);
