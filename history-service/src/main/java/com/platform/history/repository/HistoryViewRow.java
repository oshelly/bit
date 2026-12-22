package com.platform.history.repository;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Spring Data JDBC mapping of {@code history.transaction_history_view}. Column names follow the default camelCase to
 * snake_case mapping. The real primary key is composite ({@code owner_wallet_id, transaction_id}); {@code transactionId}
 * is annotated as the nominal id only because the framework requires one. Rows are written exclusively through
 * {@link HistoryViewRepository#upsert} and read through its queries, never through {@code save}.
 */
@Table(schema = "history", value = "transaction_history_view")
public record HistoryViewRow(
        UUID ownerUserId,
        UUID ownerWalletId,
        @Id UUID transactionId,
        OffsetDateTime occurredAt,
        BigDecimal amount,
        String currency,
        String transactionType,
        String direction,
        String status,
        UUID counterpartyUserId,
        String counterpartyPhone,
        String counterpartyFullName,
        String failureReason,
        UUID reversesTransactionId) {
}
