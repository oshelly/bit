package com.platform.core.repository;

import com.platform.core.domain.Money;
import com.platform.core.domain.PageResult;
import com.platform.core.domain.PaymentRequest;
import com.platform.core.domain.PaymentRequestRole;
import com.platform.core.domain.PaymentRequestStatus;
import com.platform.core.domain.port.PaymentRequestStore;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Translates between {@link PaymentRequest} and its Spring Data row; contains no SQL. */
@Repository
public class PaymentRequestStoreAdapter implements PaymentRequestStore {

    private static final int SINGLE_ROW = 1;

    private final PaymentRequestRepository paymentRequestRepository;

    public PaymentRequestStoreAdapter(PaymentRequestRepository paymentRequestRepository) {
        this.paymentRequestRepository = paymentRequestRepository;
    }

    @Override
    public boolean insertIfAbsent(PaymentRequest paymentRequest) {
        int insertedRows = paymentRequestRepository.insertIfAbsent(paymentRequest.requestId(),
                paymentRequest.requesterId(), paymentRequest.payerId(), paymentRequest.amount().amount(),
                paymentRequest.amount().currency(), paymentRequest.note(), paymentRequest.status().name(),
                paymentRequest.idempotencyKey(), paymentRequest.requestHash(),
                paymentRequest.createdAt().atOffset(ZoneOffset.UTC));
        return insertedRows == SINGLE_ROW;
    }

    @Override
    public Optional<PaymentRequest> findByIdempotencyKey(UUID requesterId, String idempotencyKey) {
        return paymentRequestRepository.findByRequesterIdAndIdempotencyKey(requesterId, idempotencyKey)
                .map(PaymentRequestStoreAdapter::toDomain);
    }

    @Override
    public Optional<PaymentRequest> findByIdForUpdate(UUID requestId) {
        return paymentRequestRepository.findByIdForUpdate(requestId).map(PaymentRequestStoreAdapter::toDomain);
    }

    @Override
    public boolean markAccepted(UUID requestId, UUID transactionId) {
        return paymentRequestRepository.markAccepted(requestId, transactionId) == SINGLE_ROW;
    }

    @Override
    public boolean markRejected(UUID requestId) {
        return paymentRequestRepository.markRejected(requestId) == SINGLE_ROW;
    }

    @Override
    public PageResult<PaymentRequest> findPage(UUID userId, PaymentRequestRole role, PaymentRequestStatus status,
                                               int page, int size) {
        boolean includeIncoming = role == PaymentRequestRole.INCOMING || role == PaymentRequestRole.ALL;
        boolean includeOutgoing = role == PaymentRequestRole.OUTGOING || role == PaymentRequestRole.ALL;
        String statusName = status == null ? null : status.name();
        long total = paymentRequestRepository.countMatching(userId, includeIncoming, includeOutgoing, statusName);
        List<PaymentRequest> items = paymentRequestRepository
                .findPage(userId, includeIncoming, includeOutgoing, statusName, size, (long) page * size)
                .stream().map(PaymentRequestStoreAdapter::toDomain).toList();
        return new PageResult<>(items, page, size, total);
    }

    private static PaymentRequest toDomain(PaymentRequestRow row) {
        OffsetDateTime resolvedAt = row.resolvedAt();
        Instant resolvedInstant = resolvedAt == null ? null : resolvedAt.toInstant();
        return new PaymentRequest(row.requestId(), row.requesterId(), row.payerId(),
                Money.of(row.amount(), row.currency().trim()), row.note(), PaymentRequestStatus.valueOf(row.status()),
                row.transactionId(), row.idempotencyKey(), row.requestHash().trim(), row.createdAt().toInstant(),
                resolvedInstant);
    }
}
