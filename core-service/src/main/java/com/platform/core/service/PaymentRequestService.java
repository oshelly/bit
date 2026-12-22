package com.platform.core.service;

import com.platform.core.domain.Money;
import com.platform.core.domain.PageResult;
import com.platform.core.domain.PaymentRequest;
import com.platform.core.domain.PaymentRequestRole;
import com.platform.core.domain.PaymentRequestStatus;
import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.RequestHash;
import com.platform.core.domain.TransferCommand;
import com.platform.core.domain.UserDirectoryEntry;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ConflictException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.ForbiddenException;
import com.platform.core.domain.exception.InvalidRequestException;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.PaymentRequestStore;
import com.platform.core.domain.port.UserDirectoryStore;
import com.platform.core.domain.port.WalletStore;
import com.platform.core.domain.Transaction;
import com.platform.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Payment requests: the requester asks, only the payer can accept or reject. Accepting runs the shared
 * {@link TransferExecutor} (payer to requester) in the same ACID transaction that locks the request row and flips it
 * to {@code ACCEPTED}, so the request status and the money can never disagree.
 */
@Service
public class PaymentRequestService {

    private static final Logger LOGGER = LoggerFactory.getLogger(PaymentRequestService.class);
    private static final int MAX_NOTE_LENGTH = 255;

    private final UserDirectoryStore users;
    private final WalletStore wallets;
    private final PaymentRequestStore requests;
    private final TransferExecutor executor;
    private final TransactionTemplate transactionTemplate;
    private final DomainMetrics metrics;

    public PaymentRequestService(UserDirectoryStore users, WalletStore wallets, PaymentRequestStore requests,
                                 TransferExecutor executor, TransactionTemplate transactionTemplate,
                                 DomainMetrics metrics) {
        this.users = users;
        this.wallets = wallets;
        this.requests = requests;
        this.executor = executor;
        this.transactionTemplate = transactionTemplate;
        this.metrics = metrics;
    }

    public PaymentRequestResult create(UUID requesterId, String payerPhoneNumber, Money amount, String note,
                                       String idempotencyKey) {
        try (LogContext.Scope ignored = LogContext.withTags(Map.of("flow", Flow.PAYMENT_REQUEST.name(),
                "step", "CREATE", "idempotency_key", String.valueOf(idempotencyKey)))) {
            LOGGER.debug("Payment request create: requester={}", requesterId);
            IdempotencyKeys.require(idempotencyKey);
            if (amount == null) {
                throw InvalidRequestException.field("amount", "must not be null");
            }
            amount.requirePositive();
            PhoneNumber payerPhone = PhoneNumber.of(payerPhoneNumber, "payerPhoneNumber");
            String cleanNote = cleanNote(note);

            // The requester must already own a provisioned wallet (saga finished): 404 RESOURCE_NOT_FOUND until then.
            wallets.findByUserId(requesterId).orElseThrow(() -> ResourceNotFoundException.walletOfUser(requesterId));

            UserDirectoryEntry payer = users.findByPhone(payerPhone)
                    .orElseThrow(() -> ResourceNotFoundException.userByPhone(payerPhone));
            if (payer.userId().equals(requesterId)) {
                throw new BusinessRuleException(ErrorCode.SELF_TRANSFER_NOT_ALLOWED);
            }
            String requestHash = RequestHash.paymentRequest(payer.userId(), amount, cleanNote);

            PaymentRequestResult result;
            Optional<PaymentRequest> existing = requests.findByIdempotencyKey(requesterId, idempotencyKey);
            if (existing.isPresent()) {
                result = replay(existing.get(), requestHash);
            } else {
                PaymentRequest created = PaymentRequest.pending(requesterId, payer.userId(), amount, cleanNote,
                        idempotencyKey, requestHash);
                if (requests.insertIfAbsent(created)) {
                    LOGGER.info("Payment request {} created", created.requestId());
                    result = new PaymentRequestResult(created, false);
                } else {
                    PaymentRequest winner = requests.findByIdempotencyKey(requesterId, idempotencyKey)
                            .orElseThrow(ResourceNotFoundException::new);
                    LOGGER.debug("Concurrent duplicate: request {} already holds this idempotency key", winner.requestId());
                    result = replay(winner, requestHash);
                }
            }
            metrics.recordPaymentRequest(PaymentRequestOperation.CREATE,
                    result.replayed() ? Outcome.DUPLICATE_SHORT_CIRCUIT : Outcome.SUCCESS);
            return result;
        } catch (RuntimeException e) {
            metrics.recordPaymentRequest(PaymentRequestOperation.CREATE, DomainMetrics.outcomeOf(e));
            throw e;
        }
    }

    public PaymentRequestResult accept(UUID callerUserId, UUID requestId, String idempotencyKey) {
        long start = System.nanoTime();
        try (LogContext.Scope ignored = LogContext.withTags(Map.of("flow", Flow.PAYMENT_REQUEST.name(),
                "step", "ACCEPT", "idempotency_key", String.valueOf(idempotencyKey)))) {
            IdempotencyKeys.require(idempotencyKey);
            PaymentRequestResult result = transactionTemplate.execute(status -> doAccept(callerUserId, requestId));
            metrics.recordPaymentRequest(PaymentRequestOperation.ACCEPT,
                    result.replayed() ? Outcome.DUPLICATE_SHORT_CIRCUIT : Outcome.SUCCESS);
            if (!result.replayed()) {
                metrics.record(Flow.P2P_TRANSFER, result.request().amount().currency(), Outcome.SUCCESS, start);
            }
            return result;
        } catch (RuntimeException e) {
            metrics.recordPaymentRequest(PaymentRequestOperation.ACCEPT, DomainMetrics.outcomeOf(e));
            throw e;
        }
    }

    public PaymentRequestResult reject(UUID callerUserId, UUID requestId) {
        try (LogContext.Scope ignored = LogContext.withTags(Map.of("flow", Flow.PAYMENT_REQUEST.name(), "step", "REJECT"))) {
            PaymentRequestResult result = transactionTemplate.execute(status -> doReject(callerUserId, requestId));
            metrics.recordPaymentRequest(PaymentRequestOperation.REJECT,
                    result.replayed() ? Outcome.DUPLICATE_SHORT_CIRCUIT : Outcome.SUCCESS);
            return result;
        } catch (RuntimeException e) {
            metrics.recordPaymentRequest(PaymentRequestOperation.REJECT, DomainMetrics.outcomeOf(e));
            throw e;
        }
    }

    public PageResult<PaymentRequest> list(UUID callerUserId, PaymentRequestRole role, PaymentRequestStatus status,
                                           int page, int size) {
        Paging.require(page, size);
        PaymentRequestRole effectiveRole = role == null ? PaymentRequestRole.ALL : role;
        LOGGER.debug("Payment request list: user={} role={} status={} page={} size={}", callerUserId, effectiveRole,
                status, page, size);
        PageResult<PaymentRequest> result = requests.findPage(callerUserId, effectiveRole, status, page, size);
        metrics.recordPaymentRequest(PaymentRequestOperation.LIST, Outcome.SUCCESS);
        return result;
    }

    private PaymentRequestResult doAccept(UUID callerUserId, UUID requestId) {
        PaymentRequest request = lockForPayer(callerUserId, requestId);
        if (request.status() == PaymentRequestStatus.ACCEPTED) {
            LOGGER.debug("Request {} already accepted: replaying", requestId);
            return new PaymentRequestResult(request, true);
        }
        // REJECTED (or any other terminal state) is rejected here by the state machine: 422 INVALID_STATE_TRANSITION.
        request.status().transitionTo(PaymentRequestStatus.ACCEPTED);

        try (LogContext.Scope scope = LogContext.withTag("step", "ACCEPT_TRANSFER")) {
            Wallet payerWallet = wallets.findByUserId(request.payerId())
                    .orElseThrow(() -> ResourceNotFoundException.walletOfUser(request.payerId()));
            Wallet requesterWallet = wallets.findByUserId(request.requesterId())
                    .orElseThrow(() -> ResourceNotFoundException.walletOfUser(request.requesterId()));
            TransferCommand command = TransferCommand.of(payerWallet.walletId(), requesterWallet.walletId(),
                    request.amount());
            String key = "payment-request:" + request.requestId();
            TransferResult transfer = executor.execute(command, key,
                    RequestHash.transfer(command.sourceWalletId(), command.targetWalletId(), request.amount()));
            Transaction transaction = transfer.transaction();
            PaymentRequest accepted = request.accepted(transaction.transactionId());
            if (!requests.markAccepted(request.requestId(), transaction.transactionId())) {
                throw new ConflictException();
            }
            LOGGER.info("Payment request {} accepted: transaction {}", requestId, transaction.transactionId());
            return new PaymentRequestResult(accepted, false);
        }
    }

    private PaymentRequestResult doReject(UUID callerUserId, UUID requestId) {
        PaymentRequest request = lockForPayer(callerUserId, requestId);
        if (request.status() == PaymentRequestStatus.REJECTED) {
            LOGGER.debug("Request {} already rejected: replaying", requestId);
            return new PaymentRequestResult(request, true);
        }
        PaymentRequest rejected = request.rejected();
        if (!requests.markRejected(requestId)) {
            throw new ConflictException();
        }
        LOGGER.info("Payment request {} rejected", requestId);
        return new PaymentRequestResult(rejected, false);
    }

    /** Locks the request row, then checks that the caller is its payer (403 otherwise). */
    private PaymentRequest lockForPayer(UUID callerUserId, UUID requestId) {
        try (LogContext.Scope scope = LogContext.withTag("step", "STATE_LOCK")) {
            PaymentRequest request = requests.findByIdForUpdate(requestId)
                    .orElseThrow(() -> ResourceNotFoundException.paymentRequest(requestId));
            if (!request.isPayer(callerUserId)) {
                LOGGER.debug("User {} is not the payer of request {}", callerUserId, requestId);
                throw new ForbiddenException();
            }
            LOGGER.debug("Request {} locked in state {}", requestId, request.status());
            return request;
        }
    }

    private PaymentRequestResult replay(PaymentRequest existing, String requestHash) {
        if (!existing.requestHash().equals(requestHash)) {
            throw new ConflictException(ErrorCode.IDEMPOTENCY_KEY_REUSED);
        }
        return new PaymentRequestResult(existing, true);
    }

    private static String cleanNote(String note) {
        boolean isNoteBlank = note == null || note.isBlank();
        if (isNoteBlank) {
            return null;
        }
        String trimmed = note.strip();
        if (trimmed.length() > MAX_NOTE_LENGTH) {
            throw InvalidRequestException.field("note", "must be at most " + MAX_NOTE_LENGTH + " characters");
        }
        return trimmed;
    }
}
