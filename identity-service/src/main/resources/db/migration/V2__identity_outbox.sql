-- identity.outbox_events: transactional outbox with lease-based claiming (locked_until) and retry accounting.
-- Appended in the same ACID transaction as the state change it announces.
CREATE TABLE outbox_events (
    event_id     UUID         NOT NULL,
    aggregate_id UUID         NOT NULL,
    event_type   VARCHAR(50)  NOT NULL,
    payload      JSONB        NOT NULL,
    status       VARCHAR(20)  NOT NULL,
    locked_until TIMESTAMPTZ,
    retry_count  INT          NOT NULL DEFAULT 0,
    tid          VARCHAR(64),
    created_at   TIMESTAMPTZ  NOT NULL,
    CONSTRAINT pk_outbox_events PRIMARY KEY (event_id),
    CONSTRAINT ck_outbox_events_status CHECK (status IN ('PENDING', 'PUBLISHED', 'DEAD')),
    CONSTRAINT ck_outbox_events_retry_count CHECK (retry_count >= 0)
);

-- Sweeper claim: WHERE status = 'PENDING' AND (locked_until IS NULL OR locked_until < now())
-- ORDER BY created_at LIMIT :batch FOR UPDATE SKIP LOCKED.
CREATE INDEX idx_outbox_events_claimable ON outbox_events (created_at) WHERE status = 'PENDING';
