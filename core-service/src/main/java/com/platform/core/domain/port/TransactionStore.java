package com.platform.core.domain.port;

import com.platform.core.domain.Transaction;

import java.util.Optional;
import java.util.UUID;

public interface TransactionStore {

    /** {@code INSERT ... ON CONFLICT (initiator_wallet_id, idempotency_key) DO NOTHING}. Returns true if inserted. */
    boolean insertIfAbsent(Transaction transaction);

    Optional<Transaction> findByIdempotencyKey(UUID initiatorWalletId, String idempotencyKey);

    Optional<Transaction> findById(UUID transactionId);

    /** {@code UPDATE ... SET status = 'COMPLETED' WHERE transaction_id = ? AND status = 'PENDING'}. True if a row changed. */
    boolean markCompletedIfPending(UUID transactionId);

    /** Moves a {@code PENDING} transaction to {@code FAILED} with a short reason code. True if a row changed. */
    boolean markFailedIfPending(UUID transactionId, String failureReason);

    /** Transactions where the wallet is source or target and that match the filter, newest first, with the counterparty resolved. */
    com.platform.core.domain.PageResult<com.platform.core.domain.TransactionHistoryItem> findHistory(
            UUID walletId, com.platform.core.domain.TransactionHistoryFilter filter, int page, int size);
}
