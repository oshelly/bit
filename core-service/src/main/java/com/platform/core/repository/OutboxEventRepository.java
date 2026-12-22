package com.platform.core.repository;

import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The only door to {@code wallet.outbox_events}. */
public interface OutboxEventRepository extends Repository<OutboxEventRow, UUID> {

    @Modifying
    @Query("""
            INSERT INTO wallet.outbox_events (event_id, aggregate_id, transaction_id, event_type, payload, tid)
            VALUES (:eventId, :aggregateId, :transactionId, :eventType, CAST(:payload AS jsonb), :tid)
            """)
    int append(@Param("eventId") UUID eventId, @Param("aggregateId") UUID aggregateId,
               @Param("transactionId") UUID transactionId, @Param("eventType") String eventType,
               @Param("payload") String payload, @Param("tid") String tid);

    /**
     * One statement: lock the claimable rows with SKIP LOCKED, then lease them. The CTE is materialized on purpose, so
     * the lock is taken before the lease update.
     */
    @Query("""
            WITH candidates AS MATERIALIZED (
                SELECT event_id FROM wallet.outbox_events
                WHERE status = 'PENDING' AND (locked_until IS NULL OR locked_until < NOW())
                ORDER BY created_at
                LIMIT :limit
                FOR UPDATE SKIP LOCKED
            )
            UPDATE wallet.outbox_events AS outbox
            SET locked_until = NOW() + make_interval(secs => :leaseSeconds)
            FROM candidates
            WHERE outbox.event_id = candidates.event_id
            RETURNING outbox.event_id, outbox.aggregate_id, outbox.transaction_id, outbox.event_type,
                      outbox.payload::text AS payload, outbox.tid, outbox.retry_count, outbox.created_at
            """)
    List<OutboxEventRow> claimBatch(@Param("limit") int limit, @Param("leaseSeconds") double leaseSeconds);

    @Modifying
    @Query("""
            UPDATE wallet.outbox_events
            SET status = 'PUBLISHED', published_at = NOW(), locked_until = NULL
            WHERE event_id = :eventId AND status = 'PENDING'
            """)
    int markPublished(@Param("eventId") UUID eventId);

    /** Row lock that serializes concurrent failure records of one event. */
    @Query("SELECT status, retry_count FROM wallet.outbox_events WHERE event_id = :eventId FOR UPDATE")
    Optional<OutboxProgressRow> lockProgress(@Param("eventId") UUID eventId);

    @Modifying
    @Query("""
            UPDATE wallet.outbox_events
            SET status = 'DEAD', retry_count = :retryCount, locked_until = NULL
            WHERE event_id = :eventId
            """)
    int markDead(@Param("eventId") UUID eventId, @Param("retryCount") int retryCount);

    @Modifying
    @Query("""
            UPDATE wallet.outbox_events
            SET retry_count = :retryCount, locked_until = NOW() + make_interval(secs => :backoffSeconds)
            WHERE event_id = :eventId
            """)
    int scheduleRetry(@Param("eventId") UUID eventId, @Param("retryCount") int retryCount,
                      @Param("backoffSeconds") double backoffSeconds);

    @Query("SELECT COUNT(*) FROM wallet.outbox_events WHERE status = 'PENDING'")
    long countPending();
}
