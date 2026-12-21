package com.platform.core.service;

import com.platform.core.domain.Transaction;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.WalletStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class TransactionQueryService {

    private static final Logger LOGGER = LoggerFactory.getLogger(TransactionQueryService.class);

    private final TransactionStore transactions;
    private final WalletStore wallets;

    public TransactionQueryService(TransactionStore transactions, WalletStore wallets) {
        this.transactions = transactions;
        this.wallets = wallets;
    }

    /**
     * Visible only to the owners of the transaction's source or target wallet. Everyone else gets the same 404 as for
     * a transaction that does not exist.
     */
    public Transaction get(UUID callerUserId, UUID transactionId) {
        Transaction transaction = transactions.findById(transactionId)
                .orElseThrow(() -> ResourceNotFoundException.transaction(transactionId));
        if (!isParty(callerUserId, transaction)) {
            LOGGER.debug("Transaction {} hidden from user {}: not a party", transactionId, callerUserId);
            throw ResourceNotFoundException.transaction(transactionId);
        }
        LOGGER.debug("Transaction lookup: transaction={} type={} status={}", transactionId, transaction.type(),
                transaction.status());
        return transaction;
    }

    private boolean isParty(UUID userId, Transaction transaction) {
        return ownedBy(userId, transaction.sourceWalletId()) || ownedBy(userId, transaction.targetWalletId());
    }

    private boolean ownedBy(UUID userId, UUID walletId) {
        return wallets.findById(walletId).map(wallet -> userId.equals(wallet.userId())).orElse(false);
    }
}
