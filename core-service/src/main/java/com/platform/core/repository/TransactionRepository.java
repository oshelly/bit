package com.platform.core.repository;

import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

/** The only door to {@code wallet.transactions}. */
public interface TransactionRepository extends Repository<TransactionRow, UUID> {

    /** @return 1 when inserted, 0 when the (initiator, idempotency key) pair already exists */
    @Modifying
    @Query("""
            INSERT INTO wallet.transactions (
                transaction_id, transaction_type, status, initiator_wallet_id, source_wallet_id, target_wallet_id,
                amount, currency, idempotency_key, request_hash, created_at, reverses_transaction_id)
            VALUES (
                :transactionId, :transactionType, :status, :initiatorWalletId, :sourceWalletId, :targetWalletId,
                :amount, :currency, :idempotencyKey, :requestHash, :createdAt, :reversesTransactionId)
            ON CONFLICT (initiator_wallet_id, idempotency_key) DO NOTHING
            """)
    int insertIfAbsent(@Param("transactionId") UUID transactionId, @Param("transactionType") String transactionType,
                       @Param("status") String status, @Param("initiatorWalletId") UUID initiatorWalletId,
                       @Param("sourceWalletId") UUID sourceWalletId, @Param("targetWalletId") UUID targetWalletId,
                       @Param("amount") BigDecimal amount, @Param("currency") String currency,
                       @Param("idempotencyKey") String idempotencyKey, @Param("requestHash") String requestHash,
                       @Param("createdAt") OffsetDateTime createdAt,
                       @Param("reversesTransactionId") UUID reversesTransactionId);

    Optional<TransactionRow> findByInitiatorWalletIdAndIdempotencyKey(UUID initiatorWalletId, String idempotencyKey);

    Optional<TransactionRow> findById(UUID transactionId);

    @Modifying
    @Query("""
            UPDATE wallet.transactions
            SET status = 'COMPLETED', version = version + 1, updated_at = NOW()
            WHERE transaction_id = :transactionId AND status = 'PENDING'
            """)
    int markCompletedIfPending(@Param("transactionId") UUID transactionId);

    @Modifying
    @Query("""
            UPDATE wallet.transactions
            SET status = 'FAILED', failure_reason = :failureReason, version = version + 1, updated_at = NOW()
            WHERE transaction_id = :transactionId AND status = 'PENDING'
            """)
    int markFailedIfPending(@Param("transactionId") UUID transactionId, @Param("failureReason") String failureReason);
}
