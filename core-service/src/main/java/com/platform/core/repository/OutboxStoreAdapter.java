package com.platform.core.repository;

import com.platform.core.domain.ClaimedOutboxEvent;
import com.platform.core.domain.OutboxEvent;
import com.platform.core.domain.OutboxRetryPolicy;
import com.platform.core.domain.OutboxStatus;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.OutboxStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

@Repository
public class OutboxStoreAdapter implements OutboxStore {

    /** One statement: lock the claimable rows with SKIP LOCKED, then lease them. The CTE is materialized on purpose. */
    private static final String CLAIM_SQL = """
            WITH candidates AS MATERIALIZED (
                SELECT event_id FROM wallet.outbox_events
                WHERE status = 'PENDING' AND (locked_until IS NULL OR locked_until < NOW())
                ORDER BY created_at
                LIMIT ?
                FOR UPDATE SKIP LOCKED
            )
            UPDATE wallet.outbox_events o
            SET locked_until = NOW() + make_interval(secs => ?)
            FROM candidates c
            WHERE o.event_id = c.event_id
            RETURNING o.event_id, o.aggregate_id, o.transaction_id, o.event_type, o.payload::text AS payload,
                      o.tid, o.retry_count, o.created_at
            """;

    private final JdbcTemplate jdbc;

    public OutboxStoreAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void append(OutboxEvent event) {
        jdbc.update(
                "INSERT INTO wallet.outbox_events (event_id, aggregate_id, transaction_id, event_type, payload, tid) "
                        + "VALUES (?, ?, ?, ?, ?::jsonb, ?)",
                event.eventId(), event.aggregateId(), event.transactionId(), event.eventType(), event.payload(),
                event.tid());
    }

    @Override
    public List<ClaimedOutboxEvent> claimBatch(int limit, Duration lease) {
        record Row(ClaimedOutboxEvent event, Timestamp createdAt) {
        }
        List<Row> rows = jdbc.query(CLAIM_SQL, (rs, n) -> new Row(new ClaimedOutboxEvent(
                rs.getObject("event_id", UUID.class), rs.getObject("aggregate_id", UUID.class),
                rs.getObject("transaction_id", UUID.class), rs.getString("event_type"), rs.getString("payload"),
                rs.getString("tid"), rs.getInt("retry_count")), rs.getTimestamp("created_at")),
                limit, lease.toMillis() / 1000.0);
        return rows.stream().sorted(Comparator.comparing(Row::createdAt)).map(Row::event).toList();
    }

    @Override
    public boolean markPublished(UUID eventId) {
        return jdbc.update("UPDATE wallet.outbox_events SET status = 'PUBLISHED', published_at = NOW(), locked_until = NULL "
                + "WHERE event_id = ? AND status = 'PENDING'", eventId) == 1;
    }

    @Override
    public OutboxStatus recordFailure(UUID eventId, OutboxRetryPolicy policy) {
        record Current(OutboxStatus status, int retryCount) {
        }
        List<Current> rows = jdbc.query("SELECT status, retry_count FROM wallet.outbox_events WHERE event_id = ? FOR UPDATE",
                (rs, n) -> new Current(OutboxStatus.valueOf(rs.getString("status")), rs.getInt("retry_count")), eventId);
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException();
        }
        Current current = rows.get(0);
        if (current.status() != OutboxStatus.PENDING) {
            return current.status();
        }
        int failures = current.retryCount() + 1;
        if (policy.isExhausted(failures)) {
            jdbc.update("UPDATE wallet.outbox_events SET status = 'DEAD', retry_count = ?, locked_until = NULL WHERE event_id = ?",
                    failures, eventId);
            return OutboxStatus.DEAD;
        }
        jdbc.update("UPDATE wallet.outbox_events SET retry_count = ?, locked_until = NOW() + make_interval(secs => ?) "
                        + "WHERE event_id = ?",
                failures, policy.backoffAfter(failures).toMillis() / 1000.0, eventId);
        return OutboxStatus.PENDING;
    }

    @Override
    public long countPending() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM wallet.outbox_events WHERE status = 'PENDING'", Long.class);
        return count == null ? 0 : count;
    }
}
