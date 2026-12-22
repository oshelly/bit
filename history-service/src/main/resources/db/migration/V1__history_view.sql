-- CQRS read model of the transaction history: ONE wide, denormalized table owned by history-service (schema "history").
-- Every row is the history of ONE transaction as seen from ONE owner wallet, projected from the
-- transactions.lifecycle.events Kafka topic. The table has no cross-table or cross-schema constraints at all:
-- the owner user and the counterparty (phone, name) are copied in at write time, so a read is a single indexed scan
-- with zero joins and zero locks. A transfer therefore has two rows (OUTGOING for the sender, INCOMING for the recipient).
CREATE TABLE transaction_history_view (
    owner_user_id           UUID          NOT NULL,
    owner_wallet_id         UUID          NOT NULL,
    transaction_id          UUID          NOT NULL,
    occurred_at             TIMESTAMPTZ   NOT NULL,
    amount                  NUMERIC(19,4) NOT NULL,
    currency                CHAR(3)       NOT NULL,
    transaction_type        VARCHAR(20)   NOT NULL,
    direction               VARCHAR(20)   NOT NULL,
    status                  VARCHAR(20)   NOT NULL,
    -- NULL for SYSTEM_CREDIT (platform credit such as the welcome balance).
    counterparty_user_id    UUID,
    counterparty_phone      VARCHAR(20),
    counterparty_full_name  VARCHAR(120),
    failure_reason          VARCHAR(255),
    reverses_transaction_id UUID,
    CONSTRAINT pk_transaction_history_view PRIMARY KEY (owner_wallet_id, transaction_id),
    CONSTRAINT ck_history_view_amount CHECK (amount > 0),
    CONSTRAINT ck_history_view_type CHECK (transaction_type IN ('DEPOSIT', 'TRANSFER', 'REVERSAL')),
    CONSTRAINT ck_history_view_direction CHECK (direction IN ('INCOMING', 'OUTGOING', 'SYSTEM_CREDIT')),
    CONSTRAINT ck_history_view_status CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED'))
);

-- Paged history of a user, newest first (stable tie-break on transaction_id).
CREATE INDEX idx_history_view_owner_time ON transaction_history_view (owner_user_id, occurred_at DESC, transaction_id DESC);
-- The same listing narrowed by type and status.
CREATE INDEX idx_history_view_owner_type_status_time
    ON transaction_history_view (owner_user_id, transaction_type, status, occurred_at DESC);
