package com.platform.core.domain;

import java.time.Instant;
import java.util.UUID;

/** A request from {@code requester} asking {@code payer} to pay. Money moves only when the payer accepts. */
public record PaymentRequest(UUID requestId, UUID requesterId, UUID payerId, Money amount, String note,
                             PaymentRequestStatus status, UUID transactionId, String idempotencyKey,
                             String requestHash, Instant createdAt, Instant resolvedAt) {

    public static PaymentRequest pending(UUID requesterId, UUID payerId, Money amount, String note,
                                         String idempotencyKey, String requestHash) {
        return new PaymentRequest(UUID.randomUUID(), requesterId, payerId, amount, note, PaymentRequestStatus.PENDING,
                null, idempotencyKey, requestHash, Instant.now(), null);
    }

    public PaymentRequest accepted(UUID acceptedTransactionId) {
        return new PaymentRequest(requestId, requesterId, payerId, amount, note,
                status.transitionTo(PaymentRequestStatus.ACCEPTED), acceptedTransactionId, idempotencyKey,
                requestHash, createdAt, Instant.now());
    }

    public PaymentRequest rejected() {
        return new PaymentRequest(requestId, requesterId, payerId, amount, note,
                status.transitionTo(PaymentRequestStatus.REJECTED), null, idempotencyKey, requestHash, createdAt,
                Instant.now());
    }

    public boolean isPayer(UUID userId) {
        return payerId.equals(userId);
    }
}
