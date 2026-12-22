-- Outbox events: transactional outbox with lease-based claiming (locked_until) and retry accounting. Events are appended
-- in the same ACID transaction as the state change they announce; the sweeper routes them to Kafka by event_type.
CREATE TABLE outbox_events (
    event_id       UUID         NOT NULL,
    aggregate_id   UUID         NOT NULL,
    -- NULL for events outside the ledger, e.g. WALLET_PROVISIONED (the saga confirmation published to wallet.lifecycle.events).
    transaction_id UUID,
    event_type     VARCHAR(40)  NOT NULL,
    payload        JSONB        NOT NULL,
    tid            VARCHAR(64),
    status         VARCHAR(12)  NOT NULL DEFAULT 'PENDING',
    locked_until   TIMESTAMPTZ,
    retry_count    INT          NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    published_at   TIMESTAMPTZ,
    CONSTRAINT pk_outbox_events PRIMARY KEY (event_id),
    CONSTRAINT fk_outbox_events_transaction FOREIGN KEY (transaction_id) REFERENCES transactions (transaction_id),
    CONSTRAINT ck_outbox_events_status CHECK (status IN ('PENDING', 'PUBLISHED', 'DEAD')),
    CONSTRAINT ck_outbox_events_retry_count CHECK (retry_count >= 0),
    CONSTRAINT ck_outbox_events_published_at CHECK ((status = 'PUBLISHED') = (published_at IS NOT NULL))
);

-- Sweeper claim: WHERE status = 'PENDING' AND (locked_until IS NULL OR locked_until < now())
-- ORDER BY created_at LIMIT :batch FOR UPDATE SKIP LOCKED.
CREATE INDEX idx_outbox_events_claimable ON outbox_events (created_at) WHERE status = 'PENDING';
