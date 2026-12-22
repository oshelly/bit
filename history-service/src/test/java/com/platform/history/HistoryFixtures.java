package com.platform.history;

import com.platform.history.domain.HistoryEntry;
import com.platform.history.domain.TransactionDirection;
import com.platform.history.domain.TransactionStatus;
import com.platform.history.domain.TransactionType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Test builders for read-model rows. */
public final class HistoryFixtures {

    public static final Instant T0 = Instant.parse("2026-12-21T14:30:00Z");

    private HistoryFixtures() {
    }

    public static HistoryEntry transfer(UUID ownerUserId, UUID ownerWalletId, UUID transactionId,
                                        TransactionDirection direction, TransactionStatus status) {
        return new HistoryEntry(ownerUserId, ownerWalletId, transactionId, T0, new BigDecimal("25.5000"), "ILS",
                TransactionType.TRANSFER, direction, status, UUID.randomUUID(), "+972521234567", "Noam Cohen", null, null);
    }

    public static HistoryEntry pendingTransfer(UUID ownerWalletId, UUID transactionId) {
        return transfer(UUID.randomUUID(), ownerWalletId, transactionId, TransactionDirection.OUTGOING, TransactionStatus.PENDING);
    }

    public static HistoryEntry withStatus(HistoryEntry e, TransactionStatus status, String failureReason) {
        return new HistoryEntry(e.ownerUserId(), e.ownerWalletId(), e.transactionId(), e.occurredAt(), e.amount(),
                e.currency(), e.transactionType(), e.direction(), status, e.counterpartyUserId(), e.counterpartyPhone(),
                e.counterpartyFullName(), failureReason, e.reversesTransactionId());
    }

    public static HistoryEntry systemCredit(UUID ownerUserId, UUID ownerWalletId) {
        return new HistoryEntry(ownerUserId, ownerWalletId, UUID.randomUUID(), T0, new BigDecimal("1000.0000"), "ILS",
                TransactionType.DEPOSIT, TransactionDirection.SYSTEM_CREDIT, TransactionStatus.PENDING, null, null, null,
                null, null);
    }
}
