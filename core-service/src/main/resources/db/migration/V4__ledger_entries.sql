-- Ledger entries: immutable, append-only double-entry journal.
-- Signed amounts: DEBIT is negative, CREDIT is positive, so DEBIT + CREDIT = 0 per transaction.
CREATE TABLE ledger_entries (
    entry_id       BIGINT GENERATED ALWAYS AS IDENTITY,
    transaction_id UUID          NOT NULL,
    wallet_id      UUID          NOT NULL,
    entry_type     VARCHAR(6)    NOT NULL,
    amount         NUMERIC(19,4) NOT NULL,
    balance_after  NUMERIC(19,4) NOT NULL,
    created_at     TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    CONSTRAINT pk_ledger_entries PRIMARY KEY (entry_id),
    CONSTRAINT fk_ledger_entries_transaction FOREIGN KEY (transaction_id) REFERENCES transactions (transaction_id),
    CONSTRAINT fk_ledger_entries_wallet FOREIGN KEY (wallet_id) REFERENCES wallets (wallet_id),
    CONSTRAINT ck_ledger_entries_type CHECK (entry_type IN ('DEBIT', 'CREDIT')),
    CONSTRAINT ck_ledger_entries_sign CHECK (
        (entry_type = 'DEBIT' AND amount < 0) OR (entry_type = 'CREDIT' AND amount > 0)),
    -- Exactly one DEBIT and one CREDIT per transaction; also serves lookups by transaction_id.
    CONSTRAINT uq_ledger_entries_txn_entry_type UNIQUE (transaction_id, entry_type)
);

-- Statement and reconciliation query: WHERE wallet_id = :id ORDER BY created_at DESC.
CREATE INDEX idx_ledger_entries_wallet_created ON ledger_entries (wallet_id, created_at DESC);

-- Immutability: history is never updated, deleted or truncated. Corrections are reversal transactions.
CREATE FUNCTION ledger_entries_reject_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'ledger_entries is immutable: % is not allowed', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_ledger_entries_immutable
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION ledger_entries_reject_mutation();

CREATE TRIGGER trg_ledger_entries_no_truncate
    BEFORE TRUNCATE ON ledger_entries
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_entries_reject_mutation();

-- Zero-sum invariant, checked at commit so both entries of a transaction can be inserted first.
CREATE FUNCTION ledger_entries_assert_zero_sum() RETURNS trigger AS $$
DECLARE
    total NUMERIC(19,4);
BEGIN
    SELECT COALESCE(SUM(amount), 0) INTO total FROM wallet.ledger_entries WHERE transaction_id = NEW.transaction_id;
    IF total <> 0 THEN
        RAISE EXCEPTION 'ledger zero-sum violated for transaction %: sum=%', NEW.transaction_id, total;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER trg_ledger_entries_zero_sum
    AFTER INSERT ON ledger_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION ledger_entries_assert_zero_sum();
