package com.platform.core.repository;

import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The only door to {@code wallet.payment_requests}. */
public interface PaymentRequestRepository extends Repository<PaymentRequestRow, UUID> {

    /** @return 1 when inserted, 0 when the (requester, idempotency key) pair already exists */
    @Modifying
    @Query("""
            INSERT INTO wallet.payment_requests (
                request_id, requester_id, payer_id, amount, currency, note, status, idempotency_key, request_hash,
                created_at)
            VALUES (
                :requestId, :requesterId, :payerId, :amount, :currency, :note, :status, :idempotencyKey,
                :requestHash, :createdAt)
            ON CONFLICT (requester_id, idempotency_key) DO NOTHING
            """)
    int insertIfAbsent(@Param("requestId") UUID requestId, @Param("requesterId") UUID requesterId,
                       @Param("payerId") UUID payerId, @Param("amount") BigDecimal amount,
                       @Param("currency") String currency, @Param("note") String note,
                       @Param("status") String status, @Param("idempotencyKey") String idempotencyKey,
                       @Param("requestHash") String requestHash, @Param("createdAt") OffsetDateTime createdAt);

    Optional<PaymentRequestRow> findByRequesterIdAndIdempotencyKey(UUID requesterId, String idempotencyKey);

    /** Row lock that serializes a concurrent accept and reject of the same request. */
    @Query("SELECT * FROM wallet.payment_requests WHERE request_id = :requestId FOR UPDATE")
    Optional<PaymentRequestRow> findByIdForUpdate(@Param("requestId") UUID requestId);

    @Modifying
    @Query("""
            UPDATE wallet.payment_requests
            SET status = 'ACCEPTED', transaction_id = :transactionId, resolved_at = NOW(), version = version + 1
            WHERE request_id = :requestId AND status = 'PENDING'
            """)
    int markAccepted(@Param("requestId") UUID requestId, @Param("transactionId") UUID transactionId);

    @Modifying
    @Query("""
            UPDATE wallet.payment_requests
            SET status = 'REJECTED', resolved_at = NOW(), version = version + 1
            WHERE request_id = :requestId AND status = 'PENDING'
            """)
    int markRejected(@Param("requestId") UUID requestId);

    /**
     * Requests the user is part of, newest first. The two flags select the user's side (payer, requester or both);
     * {@code status} is {@code null} when not filtered, and the cast gives PostgreSQL a type for that null.
     */
    @Query("""
            SELECT * FROM wallet.payment_requests
            WHERE ((CAST(:includeIncoming AS boolean) AND payer_id = :userId)
                   OR (CAST(:includeOutgoing AS boolean) AND requester_id = :userId))
              AND (CAST(:status AS varchar) IS NULL OR status = :status)
            ORDER BY created_at DESC, request_id DESC
            LIMIT :limit OFFSET :offset
            """)
    List<PaymentRequestRow> findPage(@Param("userId") UUID userId,
                                     @Param("includeIncoming") boolean includeIncoming,
                                     @Param("includeOutgoing") boolean includeOutgoing,
                                     @Param("status") String status, @Param("limit") int limit,
                                     @Param("offset") long offset);

    @Query("""
            SELECT COUNT(*) FROM wallet.payment_requests
            WHERE ((CAST(:includeIncoming AS boolean) AND payer_id = :userId)
                   OR (CAST(:includeOutgoing AS boolean) AND requester_id = :userId))
              AND (CAST(:status AS varchar) IS NULL OR status = :status)
            """)
    long countMatching(@Param("userId") UUID userId, @Param("includeIncoming") boolean includeIncoming,
                       @Param("includeOutgoing") boolean includeOutgoing, @Param("status") String status);
}
