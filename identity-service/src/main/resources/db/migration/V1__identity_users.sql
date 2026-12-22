-- identity.users: identity and credentials, owned by identity-service. The phone number is the login identifier,
-- stored as strict E.164. password_hash holds a BCrypt hash only.
-- status is the user provisioning saga state: PROVISIONING until the wallet side confirms, then ACTIVE.
CREATE TABLE users (
    user_id       UUID         NOT NULL,
    phone_number  VARCHAR(20)  NOT NULL,
    full_name     VARCHAR(120) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    time_zone     VARCHAR(64)  NOT NULL DEFAULT 'Asia/Jerusalem',
    status        VARCHAR(20)  NOT NULL DEFAULT 'PROVISIONING',
    created_at    TIMESTAMPTZ  NOT NULL,
    activated_at  TIMESTAMPTZ,
    CONSTRAINT pk_users PRIMARY KEY (user_id),
    CONSTRAINT uq_users_phone UNIQUE (phone_number),
    CONSTRAINT ck_users_phone_e164 CHECK (phone_number ~ '^\+[1-9][0-9]{7,14}$'),
    CONSTRAINT ck_users_full_name_not_blank CHECK (length(btrim(full_name)) > 0),
    CONSTRAINT ck_users_status CHECK (status IN ('PROVISIONING', 'ACTIVE')),
    CONSTRAINT ck_users_activated_at CHECK ((status = 'ACTIVE') = (activated_at IS NOT NULL))
);
