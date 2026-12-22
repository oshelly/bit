package com.platform.core.repository;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/** Spring Data JDBC mapping of {@code wallet.transactions} (V3__transactions.sql); never written through {@code save}. */
@Table(schema = "wallet", value = "transactions")
public record TransactionRow(
        @Id UUID transactionId,
        String transactionType,
        String status,
        UUID initiatorWalletId,
        UUID sourceWalletId,
        UUID targetWalletId,
        BigDecimal amount,
        String currency,
        String idempotencyKey,
        String requestHash,
        UUID reversesTransactionId,
        String failureReason,
        OffsetDateTime createdAt) {
}
