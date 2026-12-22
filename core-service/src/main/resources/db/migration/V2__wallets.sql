-- Wallets (schema wallet): current balance per wallet and the row-lock target for all balance changes.
-- wallet_id is a platform-generated surrogate key, decoupled from the owning user.
CREATE TABLE wallets (
    wallet_id   UUID          NOT NULL,
    -- Owner of a CUSTOMER wallet (exactly one wallet per user). SYSTEM_FUNDING wallets have no owner.
    user_id     UUID,
    currency    CHAR(3)       NOT NULL,
    wallet_type VARCHAR(20)   NOT NULL DEFAULT 'CUSTOMER',
    -- IANA zone id of the customer: defines the calendar day of the daily transfer limit. Validated by the API.
    time_zone   VARCHAR(64)   NOT NULL DEFAULT 'Asia/Jerusalem',
    balance     NUMERIC(19,4) NOT NULL DEFAULT 0,
    version     BIGINT        NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT pk_wallets PRIMARY KEY (wallet_id),
    -- One wallet per user; PostgreSQL allows many NULLs, so the 16 funding wallets do not collide.
    CONSTRAINT uq_wallets_user UNIQUE (user_id),
    CONSTRAINT fk_wallets_user FOREIGN KEY (user_id) REFERENCES user_directory (user_id),
    CONSTRAINT ck_wallets_owner CHECK ((wallet_type = 'SYSTEM_FUNDING' AND user_id IS NULL)
        OR (wallet_type = 'CUSTOMER' AND user_id IS NOT NULL)),
    CONSTRAINT ck_wallets_currency CHECK (currency = 'ILS'),
    CONSTRAINT ck_wallets_type CHECK (wallet_type IN ('CUSTOMER', 'SYSTEM_FUNDING')),
    -- Customer wallets are strictly non-negative; funding wallets are the external counter-party of deposits.
    CONSTRAINT ck_wallets_balance_non_negative CHECK (wallet_type = 'SYSTEM_FUNDING' OR balance >= 0)
);

-- 16 deterministic SYSTEM_FUNDING shards: wallet_id 00000000-0000-0000-0000-00000000000<hex(shard)>.
INSERT INTO wallets (wallet_id, currency, wallet_type, balance)
SELECT ('00000000-0000-0000-0000-' || lpad(to_hex(shard), 12, '0'))::uuid,
       'ILS',
       'SYSTEM_FUNDING',
       0
FROM generate_series(0, 15) AS shard;
