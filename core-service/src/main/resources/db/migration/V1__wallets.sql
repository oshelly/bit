-- Wallets: current balance per wallet and the row-lock target for all balance changes.
-- wallet_id is a platform-generated surrogate key, decoupled from the business customer_id.
CREATE TABLE wallets (
    wallet_id   UUID          NOT NULL,
    customer_id VARCHAR(64)   NOT NULL,
    currency    CHAR(3)       NOT NULL,
    wallet_type VARCHAR(20)   NOT NULL DEFAULT 'CUSTOMER',
    -- IANA zone id of the customer: defines the calendar day of the daily transfer limit. Validated by the API.
    time_zone   VARCHAR(64)   NOT NULL DEFAULT 'Asia/Jerusalem',
    balance     NUMERIC(19,4) NOT NULL DEFAULT 0,
    version     BIGINT        NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT pk_wallets PRIMARY KEY (wallet_id),
    -- Natural idempotency for wallet creation.
    CONSTRAINT uq_wallets_customer_currency UNIQUE (customer_id, currency),
    CONSTRAINT ck_wallets_currency CHECK (currency = 'ILS'),
    CONSTRAINT ck_wallets_type CHECK (wallet_type IN ('CUSTOMER', 'SYSTEM_FUNDING')),
    -- Customer wallets are strictly non-negative; funding wallets are the external counter-party of deposits.
    CONSTRAINT ck_wallets_balance_non_negative CHECK (wallet_type = 'SYSTEM_FUNDING' OR balance >= 0)
);

-- 16 deterministic SYSTEM_FUNDING shards: wallet_id 00000000-0000-0000-0000-00000000000<hex(shard)>.
INSERT INTO wallets (wallet_id, customer_id, currency, wallet_type, balance)
SELECT ('00000000-0000-0000-0000-' || lpad(to_hex(shard), 12, '0'))::uuid,
       'SYSTEM_FUNDING_' || lpad(shard::text, 2, '0'),
       'ILS',
       'SYSTEM_FUNDING',
       0
FROM generate_series(0, 15) AS shard;
