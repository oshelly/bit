package com.platform.core.domain;

import java.time.Instant;
import java.util.UUID;

/** Business transaction and idempotency record. */
public record Transaction(
        UUID transactionId,
        TransactionType type,
        TransactionStatus status,
        UUID initiatorWalletId,
        UUID sourceWalletId,
        UUID targetWalletId,
        Money amount,
        String idempotencyKey,
        String requestHash,
        String failureReason,
        UUID reversesTransactionId,
        Instant createdAt) {

    public static Transaction pendingTransfer(UUID sourceWalletId, UUID targetWalletId, Money amount,
                                              String idempotencyKey, String requestHash) {
        return new Transaction(UUID.randomUUID(), TransactionType.TRANSFER, TransactionStatus.PENDING,
                sourceWalletId, sourceWalletId, targetWalletId, amount, idempotencyKey, requestHash, null, null,
                Instant.now());
    }

    public static Transaction pendingDeposit(UUID fundingWalletId, UUID targetWalletId, Money amount,
                                             String idempotencyKey, String requestHash) {
        return new Transaction(UUID.randomUUID(), TransactionType.DEPOSIT, TransactionStatus.PENDING,
                targetWalletId, fundingWalletId, targetWalletId, amount, idempotencyKey, requestHash, null, null,
                Instant.now());
    }

    /**
     * The compensating transaction of a rejected transfer. It is already {@code COMPLETED} because its funds move
     * in the same database transaction. The recipient initiates it, with a deterministic idempotency key.
     */
    public static Transaction reversalOf(Transaction original) {
        return new Transaction(UUID.randomUUID(), TransactionType.REVERSAL, TransactionStatus.COMPLETED,
                original.targetWalletId(), original.targetWalletId(), original.sourceWalletId(), original.amount(),
                "reversal:" + original.transactionId(), RequestHash.reversal(original.transactionId()), null,
                original.transactionId(), Instant.now());
    }
}
