-- wallet.user_directory: local read model (projection) of the users owned by identity-service. It is fed by the
-- UserRegisteredEvent consumer, so the wallet schema has no database-level dependency on the identity schema.
-- It holds no credentials: only what transfers, payment requests and the history need (lookup by phone, display name,
-- and the time zone copied onto the wallet). Upserts by user_id make event redelivery idempotent.
CREATE TABLE user_directory (
    user_id      UUID         NOT NULL,
    phone_number VARCHAR(20)  NOT NULL,
    full_name    VARCHAR(120) NOT NULL,
    -- IANA zone id: the provisioned wallet copies it to fix the calendar day of the daily limit.
    time_zone    VARCHAR(64)  NOT NULL,
    synced_at    TIMESTAMPTZ  NOT NULL,
    CONSTRAINT pk_user_directory PRIMARY KEY (user_id),
    -- Phone-number lookup for transfers and payment requests (WHERE phone_number = ?).
    CONSTRAINT uq_user_directory_phone UNIQUE (phone_number),
    CONSTRAINT ck_user_directory_phone_e164 CHECK (phone_number ~ '^\+[1-9][0-9]{7,14}$'),
    CONSTRAINT ck_user_directory_full_name_not_blank CHECK (length(btrim(full_name)) > 0)
);
