package com.platform.core.service;

import com.platform.core.domain.LedgerPosting;
import com.platform.core.domain.LimitReservation;
import com.platform.core.domain.Money;
import com.platform.core.domain.OutboxEvent;
import com.platform.core.domain.RequestHash;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.TransferCommand;
import com.platform.core.domain.TransferRules;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.WalletType;
import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ConflictException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.DailyLimitStore;
import com.platform.core.domain.port.LedgerStore;
import com.platform.core.domain.port.OutboxStore;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.WalletStore;
import com.platform.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * P2P transfer with the Double-Check daily limit:
 * replay lookup, read-only ingress gate, then one DB transaction that locks both wallets in ascending
 * {@code wallet_id} order, commits the limit atomically in Redis, and compensates only on a definitive rollback.
 */
@Service
public class TransferService {

    private static final Logger LOGGER = LoggerFactory.getLogger(TransferService.class);

    private final WalletStore wallets;
    private final TransactionStore transactions;
    private final LedgerStore ledger;
    private final OutboxStore outbox;
    private final DailyLimitStore limits;
    private final TransactionTemplate transactionTemplate;
    private final DomainMetrics metrics;

    public TransferService(WalletStore wallets, TransactionStore transactions, LedgerStore ledger, OutboxStore outbox,
                           DailyLimitStore limits, TransactionTemplate transactionTemplate, DomainMetrics metrics) {
        this.wallets = wallets;
        this.transactions = transactions;
        this.ledger = ledger;
        this.outbox = outbox;
        this.limits = limits;
        this.transactionTemplate = transactionTemplate;
        this.metrics = metrics;
    }

    public TransferResult transfer(UUID callerUserId, UUID sourceWalletId, UUID targetWalletId, Money amount,
                                   String idempotencyKey) {
        long start = System.nanoTime();
        try (LogContext.Scope ignored = LogContext.withTags(Map.of(
                "flow", Flow.P2P_TRANSFER.name(), "step", "IDEMPOTENCY_CHECK",
                "account_id", String.valueOf(sourceWalletId), "idempotency_key", String.valueOf(idempotencyKey)))) {
            LOGGER.debug("Transfer requested: source={} target={} amount={}", sourceWalletId, targetWalletId,
                    amount == null ? null : amount.amount().toPlainString());
            IdempotencyKeys.require(idempotencyKey);
            TransferCommand command = TransferCommand.of(sourceWalletId, targetWalletId, amount);
            requireOwner(callerUserId, sourceWalletId);
            String requestHash = RequestHash.transfer(sourceWalletId, targetWalletId, amount);

            // 1. Semantic replay first: a retry of a completed transfer must succeed even at the daily limit.
            Optional<Transaction> existing = transactions.findByIdempotencyKey(sourceWalletId, idempotencyKey);
            TransferResult result;
            LOGGER.debug("Replay lookup for the idempotency key: {}",
                    existing.map(t -> "found transaction " + t.transactionId() + " (" + t.status() + ")").orElse("none"));
            if (existing.isPresent()) {
                result = replay(existing.get(), requestHash);
            } else {
                // 2. Ingress gate: read-only, advisory, sheds over-limit traffic before a DB connection is used.
                checkIngressGate(command);
                // 3. One local ACID transaction.
                result = transactionTemplate.execute(status -> doTransfer(command, idempotencyKey, requestHash));
            }
            metrics.record(Flow.P2P_TRANSFER, amount.currency(),
                    result.replayed() ? Outcome.DUPLICATE_SHORT_CIRCUIT : Outcome.SUCCESS, start);
            if (result.replayed()) {
                LOGGER.info("Duplicate transfer short-circuited");
            } else {
                LOGGER.info("Transfer committed");
            }
            return result;
        } catch (Exception e) {
            metrics.record(Flow.P2P_TRANSFER, amount == null ? Money.ILS : amount.currency(),
                    DomainMetrics.outcomeOf(e), start);
            throw e;
        }
    }

    /** Only the owner may spend from a wallet. Unknown and funding wallets answer the same 403: existence is not revealed. */
    private void requireOwner(UUID callerUserId, UUID sourceWalletId) {
        boolean owner = wallets.findById(sourceWalletId)
                .map(wallet -> callerUserId.equals(wallet.userId())).orElse(false);
        if (!owner) {
            LOGGER.debug("Transfer refused: user {} does not own source wallet {}", callerUserId, sourceWalletId);
            throw new com.platform.core.domain.exception.ForbiddenException();
        }
    }

    private void checkIngressGate(TransferCommand command) {
        try (LogContext.Scope ignored = LogContext.withTag("step", "LIMIT_GATE")) {
            // Non-locking read: the gate only needs the immutable time zone of the source wallet.
            ZoneId zone = wallets.findById(command.sourceWalletId())
                    .orElseThrow(() -> ResourceNotFoundException.wallet(command.sourceWalletId())).timeZone();
            limits.checkWithinLimit(command.sourceWalletId(), zone, command.amount());
            LOGGER.debug("Ingress gate passed: amount {} is within the daily limit of wallet {} (zone {})",
                    command.amount().amount().toPlainString(), command.sourceWalletId(), zone);
        } catch (BusinessRuleException e) {
            if (e.errorCode() == ErrorCode.DAILY_LIMIT_EXCEEDED) {
                metrics.recordGateRejection(Flow.P2P_TRANSFER);
                LOGGER.info("Transfer rejected by the daily limit ingress gate");
            }
            throw e;
        }
    }

    private TransferResult replay(Transaction existing, String requestHash) {
        if (!existing.requestHash().equals(requestHash)) {
            throw new ConflictException(ErrorCode.IDEMPOTENCY_KEY_REUSED);
        }
        return new TransferResult(existing, true);
    }

    private TransferResult doTransfer(TransferCommand command, String idempotencyKey, String requestHash) {
        UUID sourceId = command.sourceWalletId();
        UUID targetId = command.targetWalletId();
        Money amount = command.amount();
        requireCustomerWallet(sourceId);
        requireCustomerWallet(targetId);

        Transaction pending = Transaction.pendingTransfer(sourceId, targetId, amount, idempotencyKey, requestHash);
        if (!transactions.insertIfAbsent(pending)) {
            Transaction existing = transactions.findByIdempotencyKey(sourceId, idempotencyKey)
                    .orElseThrow(ResourceNotFoundException::new);
            LOGGER.debug("Concurrent duplicate: transaction {} already holds this idempotency key", existing.transactionId());
            return replay(existing, requestHash);
        }
        LOGGER.debug("Both wallets are customer wallets; pending transfer transaction {} inserted", pending.transactionId());

        // Both wallets locked by ONE statement in ascending wallet_id order: no lock cycle is possible.
        try (LogContext.Scope ignored = LogContext.withTag("step", "BALANCE_LOCK")) {
            List<Wallet> locked = wallets.findAllByIdForUpdate(List.of(sourceId, targetId));
            Wallet lockedSource = find(locked, sourceId);
            Wallet lockedTarget = find(locked, targetId);
            TransferRules.requireSameCurrency(lockedSource, lockedTarget);
            LOGGER.debug("Currency check passed: both wallets hold {}", lockedSource.currency());
            Wallet source = lockedSource.debit(amount);
            Wallet target = lockedTarget.credit(amount);
            LOGGER.debug("Wallets locked in ascending id order; balances after the transfer: source {} -> {}, target {} -> {}",
                    sourceId, source.balance().amount().toPlainString(), targetId,
                    target.balance().amount().toPlainString());

            // Authoritative limit decision, serialized by the source wallet row lock held above.
            try (LogContext.Scope limitScope = LogContext.withTag("step", "LIMIT_COMMIT")) {
                LimitReservation reservation = limits.commit(sourceId, lockedSource.timeZone(), amount);
                LOGGER.debug("Daily limit committed in Redis (zone {}, reservation {})",
                        lockedSource.timeZone(), reservation);
                registerCompensation(reservation);
            }

            try (LogContext.Scope ledgerScope = LogContext.withTag("step", "LEDGER_COMMIT")) {
                wallets.saveBalance(source);
                wallets.saveBalance(target);
                LedgerPosting posting = LedgerPosting.transfer(sourceId, targetId, amount);
                ledger.append(pending.transactionId(), posting.debit(), source.balance());
                ledger.append(pending.transactionId(), posting.credit(), target.balance());
                outbox.append(new OutboxEvent(UUID.randomUUID(), sourceId, pending.transactionId(),
                        OutboxEvent.TRANSFER_CREATED,
                        "{\"transactionId\":\"" + pending.transactionId() + "\",\"sourceWalletId\":\"" + sourceId
                                + "\",\"targetWalletId\":\"" + targetId + "\",\"amount\":\""
                                + amount.amount().toPlainString() + "\",\"currency\":\"" + amount.currency() + "\"}", LogContext.getTid()));
            }
        }
        return new TransferResult(pending, false);
    }

    private void requireCustomerWallet(UUID walletId) {
        WalletType type = wallets.findTypeById(walletId).orElseThrow(() -> ResourceNotFoundException.wallet(walletId));
        if (type != WalletType.CUSTOMER) {
            throw ResourceNotFoundException.wallet(walletId);
        }
    }

    private static Wallet find(List<Wallet> locked, UUID walletId) {
        return locked.stream().filter(w -> w.walletId().equals(walletId)).findFirst()
                .orElseThrow(() -> ResourceNotFoundException.wallet(walletId));
    }

    /**
     * Compensates the limit counter only when the database transaction definitively rolled back.
     * An unknown commit outcome is never compensated: over-counting is fail-closed, under-counting is not.
     */
    private void registerCompensation(LimitReservation reservation) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    compensate(reservation);
                }
            }
        });
    }

    private void compensate(LimitReservation reservation) {
        try {
            limits.compensate(reservation);
            metrics.recordCompensation(Outcome.SUCCESS);
            LOGGER.warn("Daily limit counter compensated after a rolled back transfer");
        } catch (Exception e) {
            metrics.recordCompensation(Outcome.FAILURE);
            LOGGER.error("Daily limit compensation failed; the counter stays over-counted until its TTL expires", e);
        }
    }
}
