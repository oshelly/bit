package com.platform.core.api.dto;

import com.platform.core.domain.PaymentRequest;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Schema(description = "A payment request. Money moves only when the payer accepts it.")
public record PaymentRequestResponse(
        @Schema(description = "Request id; use it in the accept and reject paths.", example = "d4e5f6a7-b8c9-4d0e-a1b2-c3d4e5f6a7b8") UUID requestId,
        @Schema(description = "User who asks for the money.", example = "3f2b8c1e-5d4a-4e7b-9c1a-0b6d2e8f4a71") UUID requesterId,
        @Schema(description = "User who is asked to pay; the only one who can accept or reject.", example = "9c1e4b2a-7d3f-4a86-b5e0-2f8a6c3d1e97") UUID payerId,
        @Schema(description = "Amount requested.", example = "40.0000") BigDecimal amount,
        @Schema(description = "Currency. Always `ILS`.", example = "ILS") String currency,
        @Schema(description = "Optional message.", example = "Dinner on Friday", nullable = true) String note,
        @Schema(description = "PENDING until the payer decides; ACCEPTED and REJECTED are final.", example = "PENDING",
                allowableValues = {"PENDING", "ACCEPTED", "REJECTED"}) String status,
        @Schema(description = "The transfer created by accepting; null until ACCEPTED.", example = "b1c2d3e4-f5a6-4b7c-8d9e-0f1a2b3c4d5e", nullable = true) UUID transactionId,
        @Schema(description = "When the request was created (UTC).", example = "2026-12-21T14:30:00Z") Instant createdAt,
        @Schema(description = "When the payer decided (UTC); null while PENDING.", example = "2026-12-21T14:35:00Z", nullable = true) Instant resolvedAt) {

    public static PaymentRequestResponse from(PaymentRequest paymentRequest) {
        return new PaymentRequestResponse(paymentRequest.requestId(), paymentRequest.requesterId(),
                paymentRequest.payerId(), paymentRequest.amount().amount(), paymentRequest.amount().currency(),
                paymentRequest.note(), paymentRequest.status().name(), paymentRequest.transactionId(),
                paymentRequest.createdAt(), paymentRequest.resolvedAt());
    }
}
