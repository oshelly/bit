package com.platform.core.repository;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

/** Spring Data JDBC mapping of {@code wallet.payment_requests} (V6__payment_requests.sql). */
@Table(schema = "wallet", value = "payment_requests")
public record PaymentRequestRow(
        @Id UUID requestId,
        UUID requesterId,
        UUID payerId,
        BigDecimal amount,
        String currency,
        String note,
        String status,
        UUID transactionId,
        String idempotencyKey,
        String requestHash,
        OffsetDateTime createdAt,
        OffsetDateTime resolvedAt) {
}
