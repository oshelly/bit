package com.platform.core.api.dto;

import com.platform.core.domain.Transaction;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransferResponse(UUID transactionId, UUID sourceWalletId, UUID targetWalletId, BigDecimal amount,
                               String currency, String status, Instant createdAt) {

    public static TransferResponse from(Transaction transaction) {
        return new TransferResponse(transaction.transactionId(), transaction.sourceWalletId(),
                transaction.targetWalletId(), transaction.amount().amount(), transaction.amount().currency(),
                transaction.status().name(), transaction.createdAt());
    }
}
