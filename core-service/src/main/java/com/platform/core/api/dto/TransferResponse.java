package com.platform.core.api.dto;

import com.platform.core.domain.Transaction;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "The transfer. Funds have moved already; `status` stays PENDING until asynchronous settlement completes it.")
public record TransferResponse(
        @Schema(description = "Transaction id; use it with `GET /api/v1/transactions/{transactionId}`.",
                example = "b1c2d3e4-f5a6-4b7c-8d9e-0f1a2b3c4d5e") UUID transactionId,
        @Schema(description = "Wallet that was debited (the caller's wallet).", example = "7a9d1c34-2b6e-4f08-8a53-c1e4d9b07f26") UUID sourceWalletId,
        @Schema(description = "Wallet that was credited (the recipient's wallet).", example = "5e8f2a61-3c9b-4d70-a1f4-6b2c8e0d9a33") UUID targetWalletId,
        @Schema(description = "Amount transferred.", example = "25.5000") BigDecimal amount,
        @Schema(description = "Currency. Always `ILS`.", example = "ILS") String currency,
        @Schema(description = "Settlement status.", example = "PENDING", allowableValues = {"PENDING", "COMPLETED", "FAILED"}) String status,
        @Schema(description = "When the transfer was created (UTC).", example = "2026-12-21T14:30:00Z") Instant createdAt) {

    public static TransferResponse from(Transaction transaction) {
        return new TransferResponse(transaction.transactionId(), transaction.sourceWalletId(),
                transaction.targetWalletId(), transaction.amount().amount(), transaction.amount().currency(),
                transaction.status().name(), transaction.createdAt());
    }
}
