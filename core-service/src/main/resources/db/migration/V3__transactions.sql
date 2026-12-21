-- Transactions: business transaction, idempotency record and settlement state machine.
-- State machine: PENDING -> COMPLETED | FAILED (terminal states are final).
CREATE TABLE transactions (
    transaction_id          UUID          NOT NULL,
    transaction_type        VARCHAR(16)   NOT NULL,
    status                  VARCHAR(16)   NOT NULL DEFAULT 'PENDING',
    initiator_wallet_id     UUID          NOT NULL,
    source_wallet_id        UUID          NOT NULL,
    target_wallet_id        UUID          NOT NULL,
    amount                  NUMERIC(19,4) NOT NULL,
    currency                CHAR(3)       NOT NULL,
    idempotency_key         VARCHAR(64)   NOT NULL,
    request_hash            CHAR(64)      NOT NULL,
    reverses_transaction_id UUID,
    failure_reason          VARCHAR(64),
    version                 BIGINT        NOT NULL DEFAULT 0,
    created_at              TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT pk_transactions PRIMARY KEY (transaction_id),
    CONSTRAINT fk_transactions_initiator FOREIGN KEY (initiator_wallet_id) REFERENCES wallets (wallet_id),
    CONSTRAINT fk_transactions_source FOREIGN KEY (source_wallet_id) REFERENCES wallets (wallet_id),
    CONSTRAINT fk_transactions_target FOREIGN KEY (target_wallet_id) REFERENCES wallets (wallet_id),
    CONSTRAINT fk_transactions_reverses FOREIGN KEY (reverses_transaction_id) REFERENCES transactions (transaction_id),
    CONSTRAINT ck_transactions_type CHECK (transaction_type IN ('DEPOSIT', 'TRANSFER', 'REVERSAL')),
    CONSTRAINT ck_transactions_status CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED')),
    CONSTRAINT ck_transactions_amount CHECK (amount > 0),
    CONSTRAINT ck_transactions_currency CHECK (currency = 'ILS'),
    CONSTRAINT ck_transactions_distinct_wallets CHECK (source_wallet_id <> target_wallet_id),
    CONSTRAINT ck_transactions_reversal CHECK ((transaction_type = 'REVERSAL') = (reverses_transaction_id IS NOT NULL)),
    CONSTRAINT ck_transactions_failure_reason CHECK (status = 'FAILED' OR failure_reason IS NULL)
);

-- Duplicate lookup and ON CONFLICT target for idempotent deposits and transfers.
CREATE UNIQUE INDEX uq_transactions_initiator_idempotency
    ON transactions (initiator_wallet_id, idempotency_key);

-- Ops query: WHERE status = 'PENDING' AND created_at < :cutoff ORDER BY created_at.
CREATE INDEX idx_transactions_pending ON transactions (created_at) WHERE status = 'PENDING';

-- A transaction can be reversed at most once, even under concurrent or redelivered settlement events.
CREATE UNIQUE INDEX uq_transactions_reverses
    ON transactions (reverses_transaction_id) WHERE reverses_transaction_id IS NOT NULL;

-- Per-wallet history: WHERE source_wallet_id = :w OR target_wallet_id = :w ORDER BY created_at DESC
-- (PostgreSQL combines the two indexes with a BitmapOr).
CREATE INDEX idx_transactions_source_created ON transactions (source_wallet_id, created_at DESC);
CREATE INDEX idx_transactions_target_created ON transactions (target_wallet_id, created_at DESC);
