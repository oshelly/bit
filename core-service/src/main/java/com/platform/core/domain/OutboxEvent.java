package com.platform.core.domain;

import java.util.UUID;

/**
 * {@code tid} is the request correlation id, stored so the asynchronous hops keep the same TID. {@code transactionId}
 * is {@code null} for events that do not belong to a ledger transaction (for example {@link #WALLET_PROVISIONED}).
 */
public record OutboxEvent(UUID eventId, UUID aggregateId, UUID transactionId, String eventType, String payload,
                          String tid) {

    public static final String DEPOSIT_CREATED = "DEPOSIT_CREATED";
    public static final String TRANSFER_CREATED = "TRANSFER_CREATED";
    public static final String WALLET_PROVISIONED = WalletProvisionedEvent.EVENT_TYPE;
    /** A wallet-scoped row for the history read model (see {@link HistoryProjectionEvent}); keyed by the owner wallet. */
    public static final String TRANSACTION_HISTORY_UPSERT = "TRANSACTION_HISTORY_UPSERT";
}
