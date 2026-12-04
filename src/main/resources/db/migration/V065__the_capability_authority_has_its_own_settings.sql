-- The capability authority keeps its setting in a table of its own.
--
-- Which endpoint answers "which capability performs this", with which tool,
-- query field and seed queries, was written to console_setting, because the
-- console was where a person set it. It is not a console setting: the
-- authority is part of the ecosystem, and an EdrakQi serving a console someone
-- else wrote, or none, still consults it. Reading the console's table from the
-- core tied the two together, so the core now has its own.
--
-- The existing rows are copied, not moved. Nothing reads them from
-- console_setting after this, and leaving them costs nothing while keeping the
-- previous release able to start against this database.
CREATE TABLE ecosystem_setting (
    key        VARCHAR(64)  PRIMARY KEY,
    value      TEXT         NOT NULL,
    updated_by VARCHAR(255) NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL
);

INSERT INTO ecosystem_setting (key, value, updated_by, updated_at)
SELECT key, value, updated_by, updated_at
FROM console_setting
WHERE key LIKE 'capabilities.authority.%';
