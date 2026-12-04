-- Console accounts (ADR-051): people a super admin lets into the console,
-- by username and password, by their Google account, or both. Until now every
-- caller arrived with a bearer from the identity provider or a pasted
-- development token; there was no one to grant access to and no one to grant it.
--
-- An account carries what a token carries (function, clearance, scopes), so a
-- person signed in this way is the same CallerIdentity any other is, and every
-- gate in EdrakQi treats them identically. The super admin is the holder of
-- the edrak.admin scope; it grants access and nothing else.
CREATE TABLE console_account (
    id                   uuid PRIMARY KEY,
    username             text NOT NULL,
    display_name         text NOT NULL,
    -- The Google account allowed to sign in as this person; verified email only.
    email                text,
    google_allowed       boolean NOT NULL DEFAULT false,
    -- BCrypt. Null: this person signs in with Google only.
    password_hash        text,
    must_change_password boolean NOT NULL DEFAULT false,
    password_changed_at  timestamptz,
    function_code        text NOT NULL,
    clearance            text NOT NULL,
    scopes               text[] NOT NULL,
    active               boolean NOT NULL DEFAULT true,
    failed_attempts      integer NOT NULL DEFAULT 0,
    locked_until         timestamptz,
    -- Every token issued before this instant is refused: deactivation, a
    -- password reset or a change of scopes ends the sessions already open.
    tokens_valid_after   timestamptz NOT NULL,
    created_at           timestamptz NOT NULL,
    created_by           text NOT NULL,
    updated_at           timestamptz NOT NULL,
    updated_by           text NOT NULL,
    last_sign_in_at      timestamptz,
    last_sign_in_method  text,
    CONSTRAINT console_account_username_lower CHECK (username = lower(username)),
    CONSTRAINT console_account_email_lower CHECK (email IS NULL OR email = lower(email)),
    CONSTRAINT console_account_clearance CHECK (clearance IN ('PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED')),
    CONSTRAINT console_account_can_sign_in CHECK (password_hash IS NOT NULL OR (google_allowed AND email IS NOT NULL)),
    CONSTRAINT console_account_scopes CHECK (scopes <@ ARRAY['edrak.read', 'edrak.propose', 'edrak.validate', 'edrak.admin']::text[])
);

CREATE UNIQUE INDEX console_account_username ON console_account (username);
CREATE UNIQUE INDEX console_account_email ON console_account (email) WHERE email IS NOT NULL;
