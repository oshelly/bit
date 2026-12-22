package com.platform.history.repository;

import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The only door to {@code history.transaction_history_view}. Every read is a single-table, lock-free query; the write is
 * one native PostgreSQL upsert (Spring Data has no derived equivalent of {@code ON CONFLICT ... DO UPDATE}).
 */
public interface HistoryViewRepository extends Repository<HistoryViewRow, UUID> {

    /**
     * The state guard is the {@code WHERE}: only a PENDING row may be overwritten, so a late PENDING event (redelivery,
     * out of order) never replaces COMPLETED or FAILED, and a terminal row is never changed again.
     *
     * @return the number of rows inserted or updated; 0 when the guard ignored the event
     */
    @Modifying
    @Query("""
            INSERT INTO history.transaction_history_view (
                owner_user_id, owner_wallet_id, transaction_id, occurred_at, amount, currency, transaction_type,
                direction, status, counterparty_user_id, counterparty_phone, counterparty_full_name, failure_reason,
                reverses_transaction_id)
            VALUES (
                :ownerUserId, :ownerWalletId, :transactionId, :occurredAt, :amount, :currency, :transactionType,
                :direction, :status, :counterpartyUserId, :counterpartyPhone, :counterpartyFullName, :failureReason,
                :reversesTransactionId)
            ON CONFLICT (owner_wallet_id, transaction_id) DO UPDATE SET
                status = EXCLUDED.status,
                failure_reason = EXCLUDED.failure_reason,
                counterparty_user_id = EXCLUDED.counterparty_user_id,
                counterparty_phone = EXCLUDED.counterparty_phone,
                counterparty_full_name = EXCLUDED.counterparty_full_name
            WHERE history.transaction_history_view.status = 'PENDING'
            """)
    int upsertRow(@Param("ownerUserId") UUID ownerUserId, @Param("ownerWalletId") UUID ownerWalletId,
                  @Param("transactionId") UUID transactionId, @Param("occurredAt") OffsetDateTime occurredAt,
                  @Param("amount") BigDecimal amount, @Param("currency") String currency,
                  @Param("transactionType") String transactionType, @Param("direction") String direction,
                  @Param("status") String status, @Param("counterpartyUserId") UUID counterpartyUserId,
                  @Param("counterpartyPhone") String counterpartyPhone,
                  @Param("counterpartyFullName") String counterpartyFullName,
                  @Param("failureReason") String failureReason,
                  @Param("reversesTransactionId") UUID reversesTransactionId);

    default boolean upsert(HistoryViewRow row) {
        int affectedRows = upsertRow(row.ownerUserId(), row.ownerWalletId(), row.transactionId(), row.occurredAt(),
                row.amount(), row.currency(), row.transactionType(), row.direction(), row.status(),
                row.counterpartyUserId(), row.counterpartyPhone(), row.counterpartyFullName(), row.failureReason(),
                row.reversesTransactionId());
        return affectedRows == 1;
    }

    /** Optional criteria are {@code null} when not applied; the casts give PostgreSQL a type for a null parameter. */
    @Query("""
            SELECT * FROM history.transaction_history_view
            WHERE owner_user_id = :ownerUserId
              AND (CAST(:occurredFrom AS timestamptz) IS NULL OR occurred_at >= CAST(:occurredFrom AS timestamptz))
              AND (CAST(:occurredTo AS timestamptz) IS NULL OR occurred_at <= CAST(:occurredTo AS timestamptz))
              AND (CAST(:transactionType AS varchar) IS NULL OR transaction_type = :transactionType)
              AND (CAST(:status AS varchar) IS NULL OR status = :status)
            ORDER BY occurred_at DESC, transaction_id DESC
            LIMIT :limit OFFSET :offset
            """)
    List<HistoryViewRow> findPage(@Param("ownerUserId") UUID ownerUserId,
                                  @Param("occurredFrom") OffsetDateTime occurredFrom,
                                  @Param("occurredTo") OffsetDateTime occurredTo,
                                  @Param("transactionType") String transactionType, @Param("status") String status,
                                  @Param("limit") int limit, @Param("offset") long offset);

    @Query("""
            SELECT COUNT(*) FROM history.transaction_history_view
            WHERE owner_user_id = :ownerUserId
              AND (CAST(:occurredFrom AS timestamptz) IS NULL OR occurred_at >= CAST(:occurredFrom AS timestamptz))
              AND (CAST(:occurredTo AS timestamptz) IS NULL OR occurred_at <= CAST(:occurredTo AS timestamptz))
              AND (CAST(:transactionType AS varchar) IS NULL OR transaction_type = :transactionType)
              AND (CAST(:status AS varchar) IS NULL OR status = :status)
            """)
    long countMatching(@Param("ownerUserId") UUID ownerUserId, @Param("occurredFrom") OffsetDateTime occurredFrom,
                       @Param("occurredTo") OffsetDateTime occurredTo,
                       @Param("transactionType") String transactionType, @Param("status") String status);

    Optional<HistoryViewRow> findByOwnerUserIdAndTransactionId(UUID ownerUserId, UUID transactionId);
}
