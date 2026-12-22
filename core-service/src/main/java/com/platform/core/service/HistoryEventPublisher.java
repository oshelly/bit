package com.platform.core.service;

import com.platform.core.domain.FundingWallets;
import com.platform.core.domain.HistoryProjectionEvent;
import com.platform.core.domain.OutboxEvent;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.TransactionDirection;
import com.platform.core.domain.UserDirectoryEntry;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.OutboxStore;
import com.platform.core.domain.port.UserDirectoryStore;
import com.platform.core.domain.port.WalletStore;
import com.platform.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * Appends the history read-model events of a transaction to the outbox: one {@link HistoryProjectionEvent} per customer
 * wallet involved (the SYSTEM_FUNDING side of a deposit has no history). It MUST run inside the same database
 * transaction as the state change it announces. The counterparty phone and name are resolved here from the local
 * {@code user_directory}, so history-service never calls back or joins across schemas.
 */
@Component
class HistoryEventPublisher {

    private static final Logger LOGGER = LoggerFactory.getLogger(HistoryEventPublisher.class);

    private final WalletStore wallets;
    private final UserDirectoryStore directory;
    private final OutboxStore outbox;

    HistoryEventPublisher(WalletStore wallets, UserDirectoryStore directory, OutboxStore outbox) {
        this.wallets = wallets;
        this.directory = directory;
        this.outbox = outbox;
    }

    void publish(Transaction transaction) {
        Party source = party(transaction.sourceWalletId());
        Party target = party(transaction.targetWalletId());
        if (source != null) {
            append(transaction, source, TransactionDirection.OUTGOING, target);
        }
        if (target != null) {
            append(transaction, target, source == null ? TransactionDirection.SYSTEM_CREDIT : TransactionDirection.INCOMING,
                    source);
        }
    }

    private void append(Transaction transaction, Party owner, TransactionDirection direction, Party counterparty) {
        HistoryProjectionEvent event = new HistoryProjectionEvent(owner.userId(), owner.walletId(),
                transaction.transactionId(), transaction.createdAt(), transaction.amount().amount(),
                transaction.amount().currency(), transaction.type(), direction, transaction.status(),
                counterparty == null ? null : counterparty.userId(),
                counterparty == null ? null : counterparty.phone(),
                counterparty == null ? null : counterparty.fullName(),
                transaction.failureReason(), transaction.reversesTransactionId());
        outbox.append(new OutboxEvent(UUID.randomUUID(), owner.walletId(), transaction.transactionId(),
                OutboxEvent.TRANSACTION_HISTORY_UPSERT, event.toPayload(), LogContext.getTid()));
        LOGGER.debug("History event appended: transaction={} ownerWallet={} direction={} status={}",
                transaction.transactionId(), owner.walletId(), direction, transaction.status());
    }

    /** The customer behind a wallet, or {@code null} for a SYSTEM_FUNDING wallet (no history of its own). */
    private Party party(UUID walletId) {
        if (FundingWallets.isFundingWalletId(walletId)) {
            return null;
        }
        Wallet wallet = wallets.findById(walletId).orElseThrow(() -> ResourceNotFoundException.wallet(walletId));
        Optional<UserDirectoryEntry> entry = directory.findById(wallet.userId());
        return new Party(wallet.userId(), walletId, entry.map(directoryEntry -> directoryEntry.phoneNumber().value()).orElse(null),
                entry.map(UserDirectoryEntry::fullName).orElse(null));
    }

    private record Party(UUID userId, UUID walletId, String phone, String fullName) {
    }
}
