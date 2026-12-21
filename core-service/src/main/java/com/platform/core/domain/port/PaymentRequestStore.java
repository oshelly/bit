package com.platform.core.domain.port;

import com.platform.core.domain.PageResult;
import com.platform.core.domain.PaymentRequest;
import com.platform.core.domain.PaymentRequestRole;
import com.platform.core.domain.PaymentRequestStatus;

import java.util.Optional;
import java.util.UUID;

public interface PaymentRequestStore {

    /** {@code INSERT ... ON CONFLICT (requester_id, idempotency_key) DO NOTHING}. True if inserted. */
    boolean insertIfAbsent(PaymentRequest request);

    Optional<PaymentRequest> findByIdempotencyKey(UUID requesterId, String idempotencyKey);

    /** {@code SELECT ... FOR UPDATE}: serializes concurrent accept and reject of one request. */
    Optional<PaymentRequest> findByIdForUpdate(UUID requestId);

    /** Guarded {@code UPDATE ... WHERE status = 'PENDING'}. True if a row changed. */
    boolean markAccepted(UUID requestId, UUID transactionId);

    /** Guarded {@code UPDATE ... WHERE status = 'PENDING'}. True if a row changed. */
    boolean markRejected(UUID requestId);

    /** Requests involving the user, newest first. {@code status} may be null (any). */
    PageResult<PaymentRequest> findPage(UUID userId, PaymentRequestRole role, PaymentRequestStatus status,
                                        int page, int size);
}
