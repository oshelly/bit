package com.platform.core.domain;

import java.util.UUID;

/** A balanced double-entry pair. */
public record LedgerPosting(LedgerEntryDraft debit, LedgerEntryDraft credit) {

    public static LedgerPosting deposit(UUID fundingWalletId, UUID targetWalletId, Money amount) {
        Money positive = amount.requirePositive();
        return new LedgerPosting(
                new LedgerEntryDraft(fundingWalletId, EntryType.DEBIT, positive.negate()),
                new LedgerEntryDraft(targetWalletId, EntryType.CREDIT, positive));
    }

    public static LedgerPosting transfer(UUID sourceWalletId, UUID targetWalletId, Money amount) {
        Money positive = amount.requirePositive();
        return new LedgerPosting(
                new LedgerEntryDraft(sourceWalletId, EntryType.DEBIT, positive.negate()),
                new LedgerEntryDraft(targetWalletId, EntryType.CREDIT, positive));
    }

    /** Compensates a transfer: debits the original recipient and credits the original sender. */
    public static LedgerPosting reversal(UUID originalSourceWalletId, UUID originalTargetWalletId, Money amount) {
        Money positive = amount.requirePositive();
        return new LedgerPosting(
                new LedgerEntryDraft(originalTargetWalletId, EntryType.DEBIT, positive.negate()),
                new LedgerEntryDraft(originalSourceWalletId, EntryType.CREDIT, positive));
    }

    public boolean isBalanced() {
        return debit.amount().add(credit.amount()).isZero();
    }
}
