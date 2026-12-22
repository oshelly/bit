package com.platform.core.repository;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.math.BigDecimal;
import java.util.UUID;

/** Spring Data JDBC mapping of {@code wallet.ledger_entries} (V4); the table is append-only, so it is only inserted. */
@Table(schema = "wallet", value = "ledger_entries")
public record LedgerEntryRow(
        @Id Long entryId,
        UUID transactionId,
        UUID walletId,
        String entryType,
        BigDecimal amount,
        BigDecimal balanceAfter) {
}
