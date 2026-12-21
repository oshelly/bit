package com.platform.core.api.dto;

import com.platform.core.domain.Transaction;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "One transaction, visible only to the owners of its source or target wallet.")
public record TransactionResponse(
        @Schema(description = "Transaction id.", example = "b1c2d3e4-f5a6-4b7c-8d9e-0f1a2b3c4d5e") UUID transactionId,
        @Schema(description = "Kind of transaction.", example = "TRANSFER", allowableValues = {"DEPOSIT", "TRANSFER", "REVERSAL"}) String type,
        @Schema(description = "Settlement status.", example = "COMPLETED", allowableValues = {"PENDING", "COMPLETED", "FAILED"}) String status,
        @Schema(description = "Debited wallet.", example = "7a9d1c34-2b6e-4f08-8a53-c1e4d9b07f26") UUID sourceWalletId,
        @Schema(description = "Credited wallet.", example = "5e8f2a61-3c9b-4d70-a1f4-6b2c8e0d9a33") UUID targetWalletId,
        @Schema(description = "Amount.", example = "25.5000") BigDecimal amount,
        @Schema(description = "Currency. Always `ILS`.", example = "ILS") String currency,
        @Schema(description = "Closed failure code, only when `status` is FAILED.", example = "SETTLEMENT_REJECTED", nullable = true) String failureReason,
        @Schema(description = "For a REVERSAL: the transaction it compensates.", example = "b1c2d3e4-f5a6-4b7c-8d9e-0f1a2b3c4d5e", nullable = true) UUID reversesTransactionId,
        @Schema(description = "When the transaction was created (UTC).", example = "2026-12-21T14:30:00Z") Instant createdAt) {

    public static TransactionResponse from(Transaction transaction) {
        return new TransactionResponse(transaction.transactionId(), transaction.type().name(),
                transaction.status().name(), transaction.sourceWalletId(), transaction.targetWalletId(),
                transaction.amount().amount(), transaction.amount().currency(), transaction.failureReason(),
                transaction.reversesTransactionId(), transaction.createdAt());
    }
}
