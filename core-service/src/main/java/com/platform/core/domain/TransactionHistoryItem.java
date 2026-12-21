package com.platform.core.domain;

import java.time.Instant;
import java.util.UUID;

/** One line of a wallet's history. The counterparty is {@code null} for {@code SYSTEM_CREDIT}. */
public record TransactionHistoryItem(UUID transactionId, Instant occurredAt, Money amount, TransactionType type,
                                     TransactionStatus status, TransactionDirection direction,
                                     PhoneNumber counterpartyPhone, String counterpartyName) {
}
