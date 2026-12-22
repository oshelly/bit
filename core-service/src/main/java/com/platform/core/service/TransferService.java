package com.platform.core.service;

import com.platform.core.domain.Money;
import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.RequestHash;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.TransferCommand;
import com.platform.core.domain.UserDirectoryEntry;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.exception.InvalidRequestException;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.UserDirectoryStore;
import com.platform.core.domain.port.WalletStore;
import com.platform.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * P2P transfer addressed by the recipient's phone number. The sender is always the authenticated user.
 * Order: validate, resolve both wallets, replay lookup, then ONE ACID transaction that runs the shared
 * {@link TransferExecutor} (ordered wallet locks, balances, zero-sum ledger, outbox event).
 */
@Service
public class TransferService {

    private static final Logger LOGGER = LoggerFactory.getLogger(TransferService.class);

    private final UserDirectoryStore users;
    private final WalletStore wallets;
    private final TransactionStore transactions;
    private final TransferExecutor executor;
    private final TransactionTemplate transactionTemplate;
    private final DomainMetrics metrics;

    public TransferService(UserDirectoryStore users, WalletStore wallets, TransactionStore transactions,
                           TransferExecutor executor, TransactionTemplate transactionTemplate, DomainMetrics metrics) {
        this.users = users;
        this.wallets = wallets;
        this.transactions = transactions;
        this.executor = executor;
        this.transactionTemplate = transactionTemplate;
        this.metrics = metrics;
    }

    public TransferResult transfer(UUID callerUserId, String recipientPhoneNumber, Money amount, String idempotencyKey) {
        long start = System.nanoTime();
        try (LogContext.Scope ignored = LogContext.withTags(Map.of(
                "flow", Flow.P2P_TRANSFER.name(), "step", "IDEMPOTENCY_CHECK",
                "idempotency_key", String.valueOf(idempotencyKey)))) {
            LOGGER.debug("Transfer requested: caller={} amount={}", callerUserId,
                    amount == null ? null : amount.amount().toPlainString());
            IdempotencyKeys.require(idempotencyKey);
            if (amount == null) {
                throw InvalidRequestException.field("amount", "must not be null");
            }
            PhoneNumber recipientPhone = PhoneNumber.of(recipientPhoneNumber, "recipientPhoneNumber");

            TransferCommand command = resolve(callerUserId, recipientPhone, amount);
            String requestHash = RequestHash.transfer(command.sourceWalletId(), command.targetWalletId(), amount);

            TransferResult result;
            try (LogContext.Scope accountScope = LogContext.withTag("account_id", String.valueOf(command.sourceWalletId()))) {
                result = process(command, idempotencyKey, requestHash);
            }

            metrics.record(Flow.P2P_TRANSFER, amount.currency(),
                    result.replayed() ? Outcome.DUPLICATE_SHORT_CIRCUIT : Outcome.SUCCESS, start);
            LOGGER.info(result.replayed() ? "Duplicate transfer short-circuited" : "Transfer committed");
            return result;
        } catch (Exception e) {
            metrics.record(Flow.P2P_TRANSFER, amount == null ? Money.ILS : amount.currency(),
                    DomainMetrics.outcomeOf(e), start);
            throw e;
        }
    }

    private TransferResult process(TransferCommand command, String idempotencyKey, String requestHash) {
        // Semantic replay first: a retry of a stored transfer returns the stored result.
        Optional<Transaction> existing = transactions.findByIdempotencyKey(command.sourceWalletId(), idempotencyKey);
        LOGGER.debug("Replay lookup for the idempotency key: {}",
                existing.map(found -> "found transaction " + found.transactionId() + " (" + found.status() + ")").orElse("none"));
        return existing.isPresent()
                ? executor.replay(existing.get(), requestHash)
                : transactionTemplate.execute(status -> executor.execute(command, idempotencyKey, requestHash));
    }

    /** Resolves the sender wallet from the caller and the recipient wallet from the phone number. */
    private TransferCommand resolve(UUID callerUserId, PhoneNumber recipientPhone, Money amount) {
        try (LogContext.Scope ignored = LogContext.withTag("step", "RESOLVE_RECIPIENT")) {
            Wallet sender = wallets.findByUserId(callerUserId)
                    .orElseThrow(() -> ResourceNotFoundException.walletOfUser(callerUserId));
            UserDirectoryEntry recipient = users.findByPhone(recipientPhone)
                    .orElseThrow(() -> ResourceNotFoundException.userByPhone(recipientPhone));
            Wallet recipientWallet = wallets.findByUserId(recipient.userId())
                    .orElseThrow(() -> ResourceNotFoundException.walletOfUser(recipient.userId()));
            LOGGER.debug("Recipient {} resolved to wallet {}; sender wallet {}", recipientPhone.masked(),
                    recipientWallet.walletId(), sender.walletId());
            return TransferCommand.of(sender.walletId(), recipientWallet.walletId(), amount);
        }
    }
}
