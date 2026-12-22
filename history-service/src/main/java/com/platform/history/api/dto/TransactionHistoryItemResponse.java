package com.platform.history.api.dto;

import com.platform.history.domain.HistoryEntry;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** One history line. {@code counterparty} is {@code null} for {@code SYSTEM_CREDIT}. */
@Schema(description = "One line of the caller's transaction history.")
public record TransactionHistoryItemResponse(
        @Schema(description = "Transaction id.", example = "b1c2d3e4-f5a6-4b7c-8d9e-0f1a2b3c4d5e") UUID transactionId,
        @Schema(description = "When the transaction happened (UTC).", example = "2026-12-21T14:30:00Z") Instant occurredAt,
        @Schema(description = "Amount (always positive; see `direction`).", example = "25.5000") BigDecimal amount,
        @Schema(description = "Currency. Always `ILS`.", example = "ILS") String currency,
        @Schema(description = "Kind of transaction.", example = "TRANSFER", allowableValues = {"DEPOSIT", "TRANSFER", "REVERSAL"}) String transactionType,
        @Schema(description = "OUTGOING: you sent it. INCOMING: you received it from a user. SYSTEM_CREDIT: money credited by the platform "
                + "(for example the welcome balance), with no counterparty.",
                example = "OUTGOING", allowableValues = {"INCOMING", "OUTGOING", "SYSTEM_CREDIT"}) String direction,
        @Schema(description = "Settlement status.", example = "COMPLETED", allowableValues = {"PENDING", "COMPLETED", "FAILED"}) String status,
        @Schema(description = "The other party; null for SYSTEM_CREDIT.", nullable = true) Counterparty counterparty,
        @Schema(description = "Closed failure code, only when `status` is FAILED.", example = "SETTLEMENT_REJECTED", nullable = true) String failureReason,
        @Schema(description = "For a REVERSAL: the transaction it compensates.", example = "b1c2d3e4-f5a6-4b7c-8d9e-0f1a2b3c4d5e", nullable = true) UUID reversesTransactionId) {

    @Schema(description = "The other party of the transaction.")
    public record Counterparty(
            @Schema(description = "International phone number.", example = "+972521234567", nullable = true) String phoneNumber,
            @Schema(description = "Full name.", example = "Noam Cohen", nullable = true) String fullName) {
    }

    public static TransactionHistoryItemResponse from(HistoryEntry entry) {
        boolean hasCounterparty = entry.counterpartyUserId() != null || entry.counterpartyPhone() != null;
        Counterparty counterparty = hasCounterparty
                ? new Counterparty(entry.counterpartyPhone(), entry.counterpartyFullName()) : null;
        return new TransactionHistoryItemResponse(entry.transactionId(), entry.occurredAt(), entry.amount(),
                entry.currency(), entry.transactionType().name(), entry.direction().name(), entry.status().name(),
                counterparty, entry.failureReason(), entry.reversesTransactionId());
    }
}
