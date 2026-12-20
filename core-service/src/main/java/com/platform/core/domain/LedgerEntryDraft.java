package com.platform.core.domain;

import java.util.UUID;

/** A signed ledger line: DEBIT amounts are negative, CREDIT amounts are positive. */
public record LedgerEntryDraft(UUID walletId, EntryType entryType, Money amount) {
}
