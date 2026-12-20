package com.platform.core.api.dto;

import com.platform.core.domain.Transaction;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransactionResponse(UUID transactionId, String type, String status, UUID sourceWalletId,
                                  UUID targetWalletId, BigDecimal amount, String currency, String failureReason,
                                  UUID reversesTransactionId, Instant createdAt) {

    public static TransactionResponse from(Transaction transaction) {
        return new TransactionResponse(transaction.transactionId(), transaction.type().name(),
                transaction.status().name(), transaction.sourceWalletId(), transaction.targetWalletId(),
                transaction.amount().amount(), transaction.amount().currency(), transaction.failureReason(),
                transaction.reversesTransactionId(), transaction.createdAt());
    }
}
