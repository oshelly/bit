package com.platform.history.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One row of {@code history.transaction_history_view}: a transaction as seen from one owner wallet. The counterparty is
 * denormalized into the row, so reading it needs no other table and no other service.
 */
public record HistoryEntry(UUID ownerUserId, UUID ownerWalletId, UUID transactionId, Instant occurredAt,
                           BigDecimal amount, String currency, TransactionType transactionType,
                           TransactionDirection direction, TransactionStatus status, UUID counterpartyUserId,
                           String counterpartyPhone, String counterpartyFullName, String failureReason,
                           UUID reversesTransactionId) {

    public HistoryEntry {
        Objects.requireNonNull(ownerUserId, "ownerUserId");
        Objects.requireNonNull(ownerWalletId, "ownerWalletId");
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(transactionType, "transactionType");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(status, "status");
    }

    @Override
    public String toString() {
        return "HistoryEntry[ownerWalletId=" + ownerWalletId + ", transactionId=" + transactionId + ", type="
                + transactionType + ", direction=" + direction + ", status=" + status + "]";
    }
}
