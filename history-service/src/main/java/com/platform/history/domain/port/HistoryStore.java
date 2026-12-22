package com.platform.history.domain.port;

import com.platform.history.domain.HistoryEntry;
import com.platform.history.domain.PageResult;
import com.platform.history.domain.TransactionHistoryFilter;

import java.util.Optional;
import java.util.UUID;

/** Port of {@code history.transaction_history_view}. Every read is a single-table, lock-free query. */
public interface HistoryStore {

    /**
     * Idempotent upsert keyed by {@code (owner_wallet_id, transaction_id)}. An existing row is overwritten only while it is
     * still {@code PENDING}, so a redelivered or out-of-order event can never undo a terminal state.
     *
     * @return true if a row was inserted or updated, false if the event was ignored by the state guard
     */
    boolean upsert(HistoryEntry entry);

    /** The caller's rows matching the filter, newest first ({@code occurred_at DESC, transaction_id DESC}). */
    PageResult<HistoryEntry> findPage(UUID ownerUserId, TransactionHistoryFilter filter, int page, int size);

    Optional<HistoryEntry> findByOwnerAndTransaction(UUID ownerUserId, UUID transactionId);
}
