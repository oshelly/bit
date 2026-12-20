package com.platform.core.repository;

import com.platform.core.domain.Money;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.TransactionStatus;
import com.platform.core.domain.TransactionType;
import com.platform.core.domain.port.TransactionStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class TransactionStoreAdapter implements TransactionStore {

    private static final RowMapper<Transaction> MAPPER = (rs, rowNum) -> new Transaction(
            rs.getObject("transaction_id", UUID.class),
            TransactionType.valueOf(rs.getString("transaction_type")),
            TransactionStatus.valueOf(rs.getString("status")),
            rs.getObject("initiator_wallet_id", UUID.class),
            rs.getObject("source_wallet_id", UUID.class),
            rs.getObject("target_wallet_id", UUID.class),
            Money.of(rs.getBigDecimal("amount"), rs.getString("currency").trim()),
            rs.getString("idempotency_key"),
            rs.getString("request_hash").trim(),
            rs.getString("failure_reason"),
            rs.getObject("reverses_transaction_id", UUID.class),
            rs.getTimestamp("created_at").toInstant());

    private final JdbcTemplate jdbc;

    public TransactionStoreAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfAbsent(Transaction t) {
        return jdbc.update(
                "INSERT INTO transactions (transaction_id, transaction_type, status, initiator_wallet_id, "
                        + "source_wallet_id, target_wallet_id, amount, currency, idempotency_key, request_hash, created_at, "
                        + "reverses_transaction_id) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT (initiator_wallet_id, idempotency_key) DO NOTHING",
                t.transactionId(), t.type().name(), t.status().name(), t.initiatorWalletId(), t.sourceWalletId(),
                t.targetWalletId(), t.amount().amount(), t.amount().currency(), t.idempotencyKey(), t.requestHash(),
                java.sql.Timestamp.from(t.createdAt()), t.reversesTransactionId()) == 1;
    }

    @Override
    public Optional<Transaction> findByIdempotencyKey(UUID initiatorWalletId, String idempotencyKey) {
        List<Transaction> rows = jdbc.query(
                "SELECT * FROM transactions WHERE initiator_wallet_id = ? AND idempotency_key = ?",
                MAPPER, initiatorWalletId, idempotencyKey);
        return rows.stream().findFirst();
    }

    @Override
    public Optional<Transaction> findById(UUID transactionId) {
        return jdbc.query("SELECT * FROM transactions WHERE transaction_id = ?", MAPPER, transactionId)
                .stream().findFirst();
    }

    @Override
    public boolean markCompletedIfPending(UUID transactionId) {
        return jdbc.update("UPDATE transactions SET status = 'COMPLETED', version = version + 1, updated_at = NOW() "
                + "WHERE transaction_id = ? AND status = 'PENDING'", transactionId) == 1;
    }

    @Override
    public boolean markFailedIfPending(UUID transactionId, String failureReason) {
        return jdbc.update("UPDATE transactions SET status = 'FAILED', failure_reason = ?, version = version + 1, "
                + "updated_at = NOW() WHERE transaction_id = ? AND status = 'PENDING'", failureReason, transactionId) == 1;
    }
}
