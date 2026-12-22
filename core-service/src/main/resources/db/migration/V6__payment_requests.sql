-- Payment requests: a requester asks a payer for money. Money moves only when the payer accepts, in the same
-- database transaction that links transaction_id and flips the status.
-- State machine: PENDING -> ACCEPTED | REJECTED (terminal states are final).
CREATE TABLE payment_requests (
    request_id      UUID          NOT NULL,
    requester_id    UUID          NOT NULL,
    payer_id        UUID          NOT NULL,
    amount          NUMERIC(19,4) NOT NULL,
    currency        CHAR(3)       NOT NULL DEFAULT 'ILS',
    note            VARCHAR(255),
    status          VARCHAR(20)   NOT NULL,
    transaction_id  UUID,
    idempotency_key VARCHAR(64)   NOT NULL,
    request_hash    CHAR(64)      NOT NULL,
    version         BIGINT        NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    resolved_at     TIMESTAMPTZ,
    CONSTRAINT pk_payment_requests PRIMARY KEY (request_id),
    CONSTRAINT fk_payment_requests_requester FOREIGN KEY (requester_id) REFERENCES user_directory (user_id),
    CONSTRAINT fk_payment_requests_payer FOREIGN KEY (payer_id) REFERENCES user_directory (user_id),
    CONSTRAINT fk_payment_requests_transaction FOREIGN KEY (transaction_id) REFERENCES transactions (transaction_id),
    CONSTRAINT ck_payment_requests_amount CHECK (amount > 0),
    CONSTRAINT ck_payment_requests_currency CHECK (currency = 'ILS'),
    CONSTRAINT ck_payment_requests_status CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED')),
    CONSTRAINT ck_payment_requests_distinct_users CHECK (requester_id <> payer_id),
    CONSTRAINT ck_payment_requests_accepted_tx CHECK ((status = 'ACCEPTED') = (transaction_id IS NOT NULL)),
    CONSTRAINT ck_payment_requests_resolved CHECK ((status = 'PENDING') = (resolved_at IS NULL))
);

-- ON CONFLICT target and replay lookup of POST /payment-requests.
CREATE UNIQUE INDEX uq_payment_requests_requester_idempotency ON payment_requests (requester_id, idempotency_key);

-- Incoming list: WHERE payer_id = ? [AND status = ?] ORDER BY created_at DESC.
CREATE INDEX idx_payment_requests_payer ON payment_requests (payer_id, status, created_at DESC);

-- Outgoing list: WHERE requester_id = ? ORDER BY created_at DESC.
CREATE INDEX idx_payment_requests_requester ON payment_requests (requester_id, created_at DESC);
