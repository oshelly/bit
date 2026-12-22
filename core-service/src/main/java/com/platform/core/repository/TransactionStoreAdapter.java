package com.platform.core.repository;

import com.platform.core.domain.Money;
import com.platform.core.domain.PageResult;
import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.TransactionDirection;
import com.platform.core.domain.TransactionHistoryFilter;
import com.platform.core.domain.TransactionHistoryItem;
import com.platform.core.domain.WalletType;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.TransactionStatus;
import com.platform.core.domain.TransactionType;
import com.platform.core.domain.port.TransactionStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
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
                "INSERT INTO wallet.transactions (transaction_id, transaction_type, status, initiator_wallet_id, "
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
                "SELECT * FROM wallet.transactions WHERE initiator_wallet_id = ? AND idempotency_key = ?",
                MAPPER, initiatorWalletId, idempotencyKey);
        return rows.stream().findFirst();
    }

    @Override
    public Optional<Transaction> findById(UUID transactionId) {
        return jdbc.query("SELECT * FROM wallet.transactions WHERE transaction_id = ?", MAPPER, transactionId)
                .stream().findFirst();
    }

    @Override
    public boolean markCompletedIfPending(UUID transactionId) {
        return jdbc.update("UPDATE wallet.transactions SET status = 'COMPLETED', version = version + 1, updated_at = NOW() "
                + "WHERE transaction_id = ? AND status = 'PENDING'", transactionId) == 1;
    }

    @Override
    public boolean markFailedIfPending(UUID transactionId, String failureReason) {
        return jdbc.update("UPDATE wallet.transactions SET status = 'FAILED', failure_reason = ?, version = version + 1, "
                + "updated_at = NOW() WHERE transaction_id = ? AND status = 'PENDING'", failureReason, transactionId) == 1;
    }

    @Override
    public PageResult<TransactionHistoryItem> findHistory(UUID walletId, TransactionHistoryFilter filter, int page,
                                                          int size) {
        // The wallet condition is parenthesized so the optional AND criteria constrain both sides of the OR.
        StringBuilder where = new StringBuilder("(t.source_wallet_id = ? OR t.target_wallet_id = ?)");
        List<Object> criteria = new ArrayList<>(List.of(walletId, walletId));
        if (filter.from() != null) {
            where.append(" AND t.created_at >= ?");
            criteria.add(java.sql.Timestamp.from(filter.from()));
        }
        if (filter.to() != null) {
            where.append(" AND t.created_at <= ?");
            criteria.add(java.sql.Timestamp.from(filter.to()));
        }
        if (filter.type() != null) {
            where.append(" AND t.transaction_type = ?");
            criteria.add(filter.type().name());
        }
        if (filter.status() != null) {
            where.append(" AND t.status = ?");
            criteria.add(filter.status().name());
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM wallet.transactions t WHERE " + where, Long.class,
                criteria.toArray());
        List<Object> args = new ArrayList<>();
        args.add(walletId);
        args.addAll(criteria);
        args.add(size);
        args.add((long) page * size);
        List<TransactionHistoryItem> items = jdbc.query(
                "SELECT t.transaction_id, t.created_at, t.amount, t.currency, t.transaction_type, t.status, "
                        + "t.source_wallet_id, sw.wallet_type AS source_type, cu.phone_number, cu.full_name "
                        + "FROM wallet.transactions t "
                        + "JOIN wallet.wallets sw ON sw.wallet_id = t.source_wallet_id "
                        + "LEFT JOIN wallet.wallets cw ON cw.wallet_id = "
                        + "  CASE WHEN t.source_wallet_id = ? THEN t.target_wallet_id ELSE t.source_wallet_id END "
                        + "LEFT JOIN wallet.user_directory cu ON cu.user_id = cw.user_id "
                        + "WHERE " + where + " "
                        + "ORDER BY t.created_at DESC, t.transaction_id DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> {
                    boolean outgoing = walletId.equals(rs.getObject("source_wallet_id", UUID.class));
                    boolean fundingSource = WalletType.SYSTEM_FUNDING.name().equals(rs.getString("source_type"));
                    String phone = rs.getString("phone_number");
                    return new TransactionHistoryItem(
                            rs.getObject("transaction_id", UUID.class),
                            rs.getTimestamp("created_at").toInstant(),
                            Money.of(rs.getBigDecimal("amount"), rs.getString("currency").trim()),
                            TransactionType.valueOf(rs.getString("transaction_type")),
                            TransactionStatus.valueOf(rs.getString("status")),
                            TransactionDirection.of(outgoing, fundingSource),
                            phone == null ? null : PhoneNumber.of(phone),
                            rs.getString("full_name"));
                },
                args.toArray());
        return new PageResult<>(items, page, size, total == null ? 0 : total);
    }
}
