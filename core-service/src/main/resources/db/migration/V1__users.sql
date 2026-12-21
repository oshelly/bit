-- Users: identity and credentials. phone_number is the login identifier, stored normalized to strict E.164.
-- password_hash holds a BCrypt hash only; the plain password is never persisted or logged.
CREATE TABLE users (
    user_id       UUID         NOT NULL,
    phone_number  VARCHAR(20)  NOT NULL,
    full_name     VARCHAR(120) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    -- IANA zone id: the wallet created at registration copies it to fix the calendar day of the daily limit.
    time_zone     VARCHAR(64)  NOT NULL DEFAULT 'Asia/Jerusalem',
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT pk_users PRIMARY KEY (user_id),
    -- Natural idempotency and duplicate guard for registration; also serves login and search lookups.
    CONSTRAINT uq_users_phone UNIQUE (phone_number),
    CONSTRAINT ck_users_phone_e164 CHECK (phone_number ~ '^\+[1-9][0-9]{7,14}$'),
    CONSTRAINT ck_users_full_name_not_blank CHECK (length(btrim(full_name)) > 0)
);
