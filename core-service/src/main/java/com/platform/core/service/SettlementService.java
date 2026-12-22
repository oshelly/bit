package com.platform.core.service;

import com.platform.core.domain.LedgerPosting;
import com.platform.core.domain.SettlementPolicy;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.TransactionStatus;
import com.platform.core.domain.TransactionType;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.exception.ConflictException;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.LedgerStore;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.WalletStore;
import com.platform.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Idempotent settlement of one {@code PENDING} transaction.
 * <ul>
 *   <li>Accepted: {@code UPDATE ... WHERE status = 'PENDING'}; a redelivery changes nothing.</li>
 *   <li>Rejected transfer: lock both wallets in ascending {@code wallet_id} order, then, if the recipient can still
 *       cover the amount, mark the original {@code FAILED} and post a {@code COMPLETED} {@code REVERSAL} with
 *       compensating ledger entries. Otherwise nothing changes and the outcome is {@code REVERSAL_BLOCKED}.</li>
 *   <li>Rejected deposit: never reversed (the customer may already have spent it): {@code REVERSAL_BLOCKED}.</li>
 * </ul>
 * The daily limit counter is never refunded.
 */
@Service
public class SettlementService {

    static final String REJECTED_REASON = "SETTLEMENT_REJECTED";

    private static final Logger LOGGER = LoggerFactory.getLogger(SettlementService.class);

    private final TransactionStore transactions;
    private final WalletStore wallets;
    private final LedgerStore ledger;
    private final SettlementPolicy policy;
    private final TransactionTemplate transactionTemplate;
    private final DomainMetrics metrics;
    private final HistoryEventPublisher history;

    public SettlementService(TransactionStore transactions, WalletStore wallets, LedgerStore ledger,
                             SettlementPolicy policy, TransactionTemplate transactionTemplate, DomainMetrics metrics,
                             HistoryEventPublisher history) {
        this.transactions = transactions;
        this.wallets = wallets;
        this.ledger = ledger;
        this.policy = policy;
        this.transactionTemplate = transactionTemplate;
        this.metrics = metrics;
        this.history = history;
    }

    public SettlementOutcome settle(UUID transactionId) {
        long start = System.nanoTime();
        try (LogContext.Scope ignored = LogContext.withTags(Map.of("flow", Flow.SETTLEMENT.name(),
                "step", "SETTLE", "transaction_id", String.valueOf(transactionId)))) {
            Transaction transaction = transactions.findById(transactionId).orElseThrow(() -> ResourceNotFoundException.transaction(transactionId));
            SettlementOutcome outcome;
            LOGGER.debug("Settlement started: transaction={} type={} status={} amount={}", transactionId,
                    transaction.type(), transaction.status(), transaction.amount().amount().toPlainString());
            if (transaction.status() != TransactionStatus.PENDING) {
                outcome = SettlementOutcome.ALREADY_SETTLED;
            } else if (policy.accepts(transaction)) {
                LOGGER.debug("Settlement policy accepted transaction {}", transactionId);
                outcome = transactionTemplate.execute(status -> complete(transaction));
            } else if (transaction.type() == TransactionType.TRANSFER) {
                LOGGER.debug("Settlement policy rejected transfer {}; attempting reversal", transactionId);
                outcome = transactionTemplate.execute(status -> reverse(transactionId));
            } else {
                outcome = SettlementOutcome.REVERSAL_BLOCKED;
            }
            if (outcome == SettlementOutcome.REVERSAL_BLOCKED) {
                metrics.recordReversalBlocked();
                LOGGER.error("Settlement rejected but cannot be reversed; the transaction stays PENDING for manual attention");
            } else {
                LOGGER.info("Settlement processed: {}", outcome);
            }
            metrics.recordSettlement(outcome, start);
            return outcome;
        }
    }

    private SettlementOutcome complete(Transaction transaction) {
        if (!transactions.markCompletedIfPending(transaction.transactionId())) {
            return SettlementOutcome.ALREADY_SETTLED;
        }
        history.publish(transaction.withStatus(TransactionStatus.COMPLETED, null));
        return SettlementOutcome.COMPLETED;
    }

    private SettlementOutcome reverse(UUID transactionId) {
        Transaction original = transactions.findById(transactionId).orElseThrow(() -> ResourceNotFoundException.transaction(transactionId));
        try (LogContext.Scope ignored = LogContext.withTag("step", "SETTLE_REVERSE")) {
            // Ascending wallet_id order inside one statement: same lock order as transfers and deposits.
            List<Wallet> locked = wallets.findAllByIdForUpdate(
                    List.of(original.sourceWalletId(), original.targetWalletId()));
            // Re-read under the wallet locks: a concurrent delivery may have settled it while this one waited.
            Transaction current = transactions.findById(transactionId).orElseThrow(() -> ResourceNotFoundException.transaction(transactionId));
            if (current.status() != TransactionStatus.PENDING) {
                return SettlementOutcome.ALREADY_SETTLED;
            }
            Wallet sender = find(locked, original.sourceWalletId());
            Wallet recipient = find(locked, original.targetWalletId());
            LOGGER.debug("Wallets locked for reversal: recipient {} holds {} against {} to return", recipient.walletId(),
                    recipient.balance().amount().toPlainString(), original.amount().amount().toPlainString());
            if (recipient.balance().compareTo(original.amount()) < 0) {
                return SettlementOutcome.REVERSAL_BLOCKED;
            }
            if (!transactions.markFailedIfPending(transactionId, REJECTED_REASON)) {
                return SettlementOutcome.ALREADY_SETTLED;
            }
            Transaction reversal = Transaction.reversalOf(original);
            if (!transactions.insertIfAbsent(reversal)) {
                throw new ConflictException();
            }
            Wallet debited = recipient.debit(original.amount());
            Wallet credited = sender.credit(original.amount());
            wallets.saveBalance(debited);
            wallets.saveBalance(credited);
            LedgerPosting posting = LedgerPosting.reversal(original.sourceWalletId(), original.targetWalletId(),
                    original.amount());
            ledger.append(reversal.transactionId(), posting.debit(), debited.balance());
            ledger.append(reversal.transactionId(), posting.credit(), credited.balance());
            history.publish(original.withStatus(TransactionStatus.FAILED, REJECTED_REASON));
            history.publish(reversal);
            LOGGER.debug("Reversal transaction {} posted; original {} is now FAILED", reversal.transactionId(), transactionId);
            return SettlementOutcome.REVERSED;
        }
    }

    private static Wallet find(List<Wallet> locked, UUID walletId) {
        return locked.stream().filter(lockedWallet -> lockedWallet.walletId().equals(walletId)).findFirst()
                .orElseThrow(() -> ResourceNotFoundException.wallet(walletId));
    }
}
