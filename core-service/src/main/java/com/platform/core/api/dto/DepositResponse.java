package com.platform.core.api.dto;

import com.platform.core.domain.Transaction;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record DepositResponse(UUID transactionId, UUID walletId, BigDecimal amount, String currency, String status,
                              Instant createdAt) {

    public static DepositResponse from(Transaction transaction) {
        return new DepositResponse(transaction.transactionId(), transaction.targetWalletId(),
                transaction.amount().amount(), transaction.amount().currency(), transaction.status().name(),
                transaction.createdAt());
    }
}
