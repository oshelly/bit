package com.platform.core.domain;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TransferPostingTest {

    @Test
    void transferPostingDebitsSourceAndCreditsTargetAndSumsToZero() {
        UUID source = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        Money amount = Money.ils("42.4242");

        LedgerPosting posting = LedgerPosting.transfer(source, target, amount);

        assertThat(posting.debit().walletId()).isEqualTo(source);
        assertThat(posting.debit().amount()).isEqualTo(amount.negate());
        assertThat(posting.credit().walletId()).isEqualTo(target);
        assertThat(posting.credit().amount()).isEqualTo(amount);
        assertThat(posting.isBalanced()).isTrue();
    }

    @Test
    void pendingTransferUsesSourceAsInitiatorForIdempotency() {
        UUID source = UUID.randomUUID();
        UUID target = UUID.randomUUID();

        Transaction transaction = Transaction.pendingTransfer(source, target, Money.ils("5"), "key-1", "hash");

        assertThat(transaction.type()).isEqualTo(TransactionType.TRANSFER);
        assertThat(transaction.status()).isEqualTo(TransactionStatus.PENDING);
        assertThat(transaction.initiatorWalletId()).isEqualTo(source);
        assertThat(transaction.sourceWalletId()).isEqualTo(source);
        assertThat(transaction.targetWalletId()).isEqualTo(target);
    }

    @Test
    void transferRequestHashDependsOnDirectionAndAmount() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        String hash = RequestHash.transfer(a, b, Money.ils("10"));

        assertThat(hash).hasSize(64);
        assertThat(RequestHash.transfer(a, b, Money.ils("10.0000"))).isEqualTo(hash);
        assertThat(RequestHash.transfer(b, a, Money.ils("10"))).isNotEqualTo(hash);
        assertThat(RequestHash.transfer(a, b, Money.ils("11"))).isNotEqualTo(hash);
        assertThat(RequestHash.deposit(a, Money.ils("10"))).isNotEqualTo(hash);
    }
}
