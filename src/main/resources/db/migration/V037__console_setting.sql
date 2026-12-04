-- Settings a person changes from the console at runtime - the conversation's
-- model, today. Keys stay in the environment; this holds the choice.
CREATE TABLE console_setting (
    key        VARCHAR(64)  PRIMARY KEY,
    value      TEXT         NOT NULL,
    updated_by VARCHAR(255) NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL
);
