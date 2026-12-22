package com.platform.core.service;

import com.platform.core.domain.FundingWallets;
import com.platform.core.domain.LedgerPosting;
import com.platform.core.domain.Money;
import com.platform.core.domain.OutboxEvent;
import com.platform.core.domain.RequestHash;
import com.platform.core.domain.Transaction;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.UUID;

@Service
public class DepositService {

    private static final Logger LOGGER = LoggerFactory.getLogger(DepositService.class);

    private final WalletStore wallets;
    private final TransactionStore transactions;
    private final LedgerStore ledger;
    private final OutboxStore outbox;
    private final TransactionTemplate transactionTemplate;
    private final DomainMetrics metrics;
    private final HistoryEventPublisher history;

    public DepositService(WalletStore wallets, TransactionStore transactions, LedgerStore ledger, OutboxStore outbox,
                          TransactionTemplate transactionTemplate, DomainMetrics metrics,
                          HistoryEventPublisher history) {
        this.wallets = wallets;
        this.transactions = transactions;
        this.ledger = ledger;
        this.outbox = outbox;
        this.transactionTemplate = transactionTemplate;
        this.metrics = metrics;
        this.history = history;
    }

    public DepositResult deposit(UUID walletId, Money amount, String idempotencyKey) {
        long start = System.nanoTime();
        try (LogContext.Scope ignored = LogContext.withTags(Map.of(
                "flow", Flow.DEPOSIT.name(), "step", "DEPOSIT_COMMIT", "account_id", String.valueOf(walletId),
                "idempotency_key", String.valueOf(idempotencyKey)))) {
            LOGGER.debug("Deposit requested: wallet={} amount={} {}", walletId, amount.amount().toPlainString(),
                    amount.currency());
            IdempotencyKeys.require(idempotencyKey);
            amount.requirePositive();
            DepositResult result = transactionTemplate.execute(status -> doDeposit(walletId, amount, idempotencyKey));
            metrics.record(Flow.DEPOSIT, amount.currency(),
                    result.replayed() ? Outcome.DUPLICATE_SHORT_CIRCUIT : Outcome.SUCCESS, start);
            if (result.replayed()) {
                LOGGER.info("Duplicate deposit short-circuited");
            } else {
                LOGGER.info("Deposit committed");
            }
            return result;
        } catch (Exception e) {
            metrics.record(Flow.DEPOSIT, amount == null ? Money.ILS : amount.currency(), DomainMetrics.outcomeOf(e), start);
            throw e;
        }
    }

    private DepositResult doDeposit(UUID walletId, Money amount, String idempotencyKey) {
        WalletType type = wallets.findTypeById(walletId).orElseThrow(() -> ResourceNotFoundException.wallet(walletId));
        if (type != WalletType.CUSTOMER) {
            throw ResourceNotFoundException.wallet(walletId);
        }

        UUID fundingWalletId = FundingWallets.walletIdFor(walletId);
        String requestHash = RequestHash.deposit(walletId, amount);
        Transaction pending = Transaction.pendingDeposit(fundingWalletId, walletId, amount, idempotencyKey, requestHash);

        LOGGER.debug("Deposit target is a customer wallet; funding wallet {} selected", fundingWalletId);
        if (!transactions.insertIfAbsent(pending)) {
            Transaction existing = transactions.findByIdempotencyKey(walletId, idempotencyKey)
                    .orElseThrow(ResourceNotFoundException::new);
            boolean sameRequest = existing.requestHash().equals(requestHash);
            LOGGER.debug("Idempotency key already used by transaction {} (status {}); same request: {}",
                    existing.transactionId(), existing.status(), sameRequest);
            if (!sameRequest) {
                throw new ConflictException(ErrorCode.IDEMPOTENCY_KEY_REUSED);
            }
            return new DepositResult(existing, true);
        }
        LOGGER.debug("Pending deposit transaction {} inserted", pending.transactionId());

        // Only the target customer wallet is locked. The funding wallet is debited by one atomic UPDATE.
        Wallet locked = wallets.findByIdForUpdate(walletId).orElseThrow(() -> ResourceNotFoundException.wallet(walletId));
        Wallet credited = locked.credit(amount);
        wallets.saveBalance(credited);
        Money fundingBalanceAfter = wallets.debitFundingWallet(fundingWalletId, amount);
        LOGGER.debug("Balances updated: wallet {} -> {}, funding wallet {} -> {}", walletId,
                credited.balance().amount().toPlainString(), fundingWalletId,
                fundingBalanceAfter.amount().toPlainString());

        LedgerPosting posting = LedgerPosting.deposit(fundingWalletId, walletId, amount);
        ledger.append(pending.transactionId(), posting.debit(), fundingBalanceAfter);
        ledger.append(pending.transactionId(), posting.credit(), credited.balance());

        outbox.append(new OutboxEvent(UUID.randomUUID(), walletId, pending.transactionId(), OutboxEvent.DEPOSIT_CREATED,
                "{\"transactionId\":\"" + pending.transactionId() + "\",\"walletId\":\"" + walletId
                        + "\",\"amount\":\"" + amount.amount().toPlainString() + "\",\"currency\":\""
                        + amount.currency() + "\"}", LogContext.getTid()));
        history.publish(pending);
        LOGGER.debug("Ledger entries and {} outbox event appended for transaction {}", OutboxEvent.DEPOSIT_CREATED,
                pending.transactionId());
        return new DepositResult(pending, false);
    }
}
