package com.platform.core.repository;

import com.platform.core.domain.Money;
import com.platform.core.domain.PageResult;
import com.platform.core.domain.PaymentRequest;
import com.platform.core.domain.PaymentRequestRole;
import com.platform.core.domain.PaymentRequestStatus;
import com.platform.core.domain.port.PaymentRequestStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class PaymentRequestStoreAdapter implements PaymentRequestStore {

    private static final RowMapper<PaymentRequest> MAPPER = (rs, rowNum) -> new PaymentRequest(
            rs.getObject("request_id", UUID.class),
            rs.getObject("requester_id", UUID.class),
            rs.getObject("payer_id", UUID.class),
            Money.of(rs.getBigDecimal("amount"), rs.getString("currency").trim()),
            rs.getString("note"),
            PaymentRequestStatus.valueOf(rs.getString("status")),
            rs.getObject("transaction_id", UUID.class),
            rs.getString("idempotency_key"),
            rs.getString("request_hash").trim(),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("resolved_at") == null ? null : rs.getTimestamp("resolved_at").toInstant());

    private final JdbcTemplate jdbc;

    public PaymentRequestStoreAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfAbsent(PaymentRequest r) {
        return jdbc.update(
                "INSERT INTO wallet.payment_requests (request_id, requester_id, payer_id, amount, currency, note, status, "
                        + "idempotency_key, request_hash, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT (requester_id, idempotency_key) DO NOTHING",
                r.requestId(), r.requesterId(), r.payerId(), r.amount().amount(), r.amount().currency(), r.note(),
                r.status().name(), r.idempotencyKey(), r.requestHash(), Timestamp.from(r.createdAt())) == 1;
    }

    @Override
    public Optional<PaymentRequest> findByIdempotencyKey(UUID requesterId, String idempotencyKey) {
        return jdbc.query("SELECT * FROM wallet.payment_requests WHERE requester_id = ? AND idempotency_key = ?",
                MAPPER, requesterId, idempotencyKey).stream().findFirst();
    }

    @Override
    public Optional<PaymentRequest> findByIdForUpdate(UUID requestId) {
        return jdbc.query("SELECT * FROM wallet.payment_requests WHERE request_id = ? FOR UPDATE", MAPPER, requestId)
                .stream().findFirst();
    }

    @Override
    public boolean markAccepted(UUID requestId, UUID transactionId) {
        return jdbc.update("UPDATE wallet.payment_requests SET status = 'ACCEPTED', transaction_id = ?, resolved_at = NOW(), "
                + "version = version + 1 WHERE request_id = ? AND status = 'PENDING'", transactionId, requestId) == 1;
    }

    @Override
    public boolean markRejected(UUID requestId) {
        return jdbc.update("UPDATE wallet.payment_requests SET status = 'REJECTED', resolved_at = NOW(), "
                + "version = version + 1 WHERE request_id = ? AND status = 'PENDING'", requestId) == 1;
    }

    @Override
    public PageResult<PaymentRequest> findPage(UUID userId, PaymentRequestRole role, PaymentRequestStatus status,
                                               int page, int size) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(switch (role) {
            case INCOMING -> "payer_id = ?";
            case OUTGOING -> "requester_id = ?";
            case ALL -> "(payer_id = ? OR requester_id = ?)";
        });
        args.add(userId);
        if (role == PaymentRequestRole.ALL) {
            args.add(userId);
        }
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status.name());
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM wallet.payment_requests WHERE " + where, Long.class,
                args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<PaymentRequest> items = jdbc.query("SELECT * FROM wallet.payment_requests WHERE " + where
                + " ORDER BY created_at DESC, request_id DESC LIMIT ? OFFSET ?", MAPPER, pageArgs.toArray());
        return new PageResult<>(items, page, size, total == null ? 0 : total);
    }
}
