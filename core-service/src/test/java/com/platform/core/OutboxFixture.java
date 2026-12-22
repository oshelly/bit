package com.platform.core;

import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

/** Inserts outbox rows (with their wallet and transaction) directly, for store and sweeper tests. */
public final class OutboxFixture {

    public static final UUID FUNDING_0 = UUID.fromString("00000000-0000-0000-0000-000000000000");

    private OutboxFixture() {
    }

    /** Marks every row left by other tests as DEAD so claims in a test only see that test's own rows. */
    public static void neutralizeExistingPendingEvents(JdbcTemplate jdbc) {
        jdbc.update("UPDATE wallet.outbox_events SET status = 'DEAD' WHERE status = 'PENDING'");
    }

    /** Sets aside the history read-model events so a relay test only sees the ledger event it is about. */
    public static void neutralizeHistoryEvents(JdbcTemplate jdbc) {
        jdbc.update("UPDATE wallet.outbox_events SET status = 'DEAD' WHERE status = 'PENDING' AND event_type = 'TRANSACTION_HISTORY_UPSERT'");
    }

    public static UUID insertEvent(JdbcTemplate jdbc, Instant createdAt) {
        UUID wallet = UUID.randomUUID();
        UUID owner = UserFixture.insertUser(jdbc);
        jdbc.update("INSERT INTO wallet.wallets (wallet_id, user_id, currency) VALUES (?, ?, 'ILS')",
                wallet, owner);
        UUID transaction = UUID.randomUUID();
        jdbc.update("INSERT INTO wallet.transactions (transaction_id, transaction_type, initiator_wallet_id, source_wallet_id, "
                        + "target_wallet_id, amount, currency, idempotency_key, request_hash) "
                        + "VALUES (?, 'DEPOSIT', ?, ?, ?, 1, 'ILS', ?, ?)",
                transaction, wallet, FUNDING_0, wallet, "key-" + transaction, "h".repeat(64));
        UUID event = UUID.randomUUID();
        jdbc.update("INSERT INTO wallet.outbox_events (event_id, aggregate_id, transaction_id, event_type, payload, tid, created_at) "
                        + "VALUES (?, ?, ?, 'DEPOSIT_CREATED', ?::jsonb, ?, ?)",
                event, wallet, transaction, "{\"transactionId\":\"" + transaction + "\"}", "tid-" + event,
                Timestamp.from(createdAt));
        return event;
    }

    public static BigDecimal secondsUntilUnlocked(JdbcTemplate jdbc, UUID eventId) {
        return jdbc.queryForObject("SELECT EXTRACT(EPOCH FROM (locked_until - NOW())) FROM wallet.outbox_events WHERE event_id = ?",
                BigDecimal.class, eventId);
    }
}
