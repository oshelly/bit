package com.platform.core.domain;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ReversalPostingTest {

    @Test
    void reversalPostingDebitsTheOriginalRecipientAndCreditsTheOriginalSenderAndIsBalanced() {
        UUID sender = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        Money amount = Money.ils("42.4242");

        LedgerPosting posting = LedgerPosting.reversal(sender, recipient, amount);

        assertThat(posting.debit().walletId()).isEqualTo(recipient);
        assertThat(posting.debit().entryType()).isEqualTo(EntryType.DEBIT);
        assertThat(posting.debit().amount()).isEqualTo(amount.negate());
        assertThat(posting.credit().walletId()).isEqualTo(sender);
        assertThat(posting.credit().entryType()).isEqualTo(EntryType.CREDIT);
        assertThat(posting.credit().amount()).isEqualTo(amount);
        assertThat(posting.isBalanced()).isTrue();
    }

    @Test
    void reversalTransactionIsCompletedAndLinkedToTheOriginalWithADeterministicKey() {
        UUID sender = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        Transaction original = Transaction.pendingTransfer(sender, recipient, Money.ils("5"), "key-1", "hash");

        Transaction reversal = Transaction.reversalOf(original);

        assertThat(reversal.type()).isEqualTo(TransactionType.REVERSAL);
        assertThat(reversal.status()).isEqualTo(TransactionStatus.COMPLETED);
        assertThat(reversal.reversesTransactionId()).isEqualTo(original.transactionId());
        assertThat(reversal.initiatorWalletId()).isEqualTo(recipient);
        assertThat(reversal.sourceWalletId()).isEqualTo(recipient);
        assertThat(reversal.targetWalletId()).isEqualTo(sender);
        assertThat(reversal.amount()).isEqualTo(original.amount());
        assertThat(reversal.idempotencyKey()).isEqualTo("reversal:" + original.transactionId());
        assertThat(reversal.requestHash()).hasSize(64);
        assertThat(Transaction.reversalOf(original).requestHash()).isEqualTo(reversal.requestHash());
    }
}
