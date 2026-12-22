package com.platform.core.service;

import com.platform.core.domain.LedgerPosting;
import com.platform.core.domain.Money;
import com.platform.core.domain.OutboxEvent;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.TransferCommand;
import com.platform.core.domain.TransferRules;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.WalletType;
import com.platform.core.domain.exception.ConflictException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.LedgerStore;
import com.platform.core.domain.port.OutboxStore;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.WalletStore;
import com.platform.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * The money-moving core of a P2P transfer, shared by direct transfers and accepted payment requests.
 * It MUST be called inside an open database transaction: it inserts the idempotent transaction row, locks both wallets
 * in ascending {@code wallet_id} order, moves the balances, appends the zero-sum ledger pair and the outbox event.
 */
@Component
class TransferExecutor {

    private static final Logger LOGGER = LoggerFactory.getLogger(TransferExecutor.class);

    private final WalletStore wallets;
    private final TransactionStore transactions;
    private final LedgerStore ledger;
    private final OutboxStore outbox;
    private final HistoryEventPublisher history;

    TransferExecutor(WalletStore wallets, TransactionStore transactions, LedgerStore ledger, OutboxStore outbox,
                     HistoryEventPublisher history) {
        this.wallets = wallets;
        this.transactions = transactions;
        this.ledger = ledger;
        this.outbox = outbox;
        this.history = history;
    }

    /** A stored transaction answers a retry only when its request hash matches; otherwise the key was reused. */
    TransferResult replay(Transaction existing, String requestHash) {
        if (!existing.requestHash().equals(requestHash)) {
            throw new ConflictException(ErrorCode.IDEMPOTENCY_KEY_REUSED);
        }
        return new TransferResult(existing, true);
    }

    TransferResult execute(TransferCommand command, String idempotencyKey, String requestHash) {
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
        LOGGER.debug("Pending transfer transaction {} inserted", pending.transactionId());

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
                                + amount.amount().toPlainString() + "\",\"currency\":\"" + amount.currency() + "\"}",
                        LogContext.getTid()));
                history.publish(pending);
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
        return locked.stream().filter(lockedWallet -> lockedWallet.walletId().equals(walletId)).findFirst()
                .orElseThrow(() -> ResourceNotFoundException.wallet(walletId));
    }
}
