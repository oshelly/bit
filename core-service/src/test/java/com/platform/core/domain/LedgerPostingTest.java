package com.platform.core.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class LedgerPostingTest {

    @Test
    void depositPostingDebitsFundingAndCreditsTargetAndSumsToZero() {
        UUID funding = FundingWallets.walletIdForShard(3);
        UUID target = UUID.randomUUID();
        Money amount = Money.ils(new BigDecimal("125.5"));

        LedgerPosting posting = LedgerPosting.deposit(funding, target, amount);

        assertThat(posting.debit().walletId()).isEqualTo(funding);
        assertThat(posting.debit().entryType()).isEqualTo(EntryType.DEBIT);
        assertThat(posting.debit().amount()).isEqualTo(amount.negate());
        assertThat(posting.credit().walletId()).isEqualTo(target);
        assertThat(posting.credit().entryType()).isEqualTo(EntryType.CREDIT);
        assertThat(posting.credit().amount()).isEqualTo(amount);
        assertThat(posting.debit().amount().add(posting.credit().amount()).isZero()).isTrue();
        assertThat(posting.isBalanced()).isTrue();
    }

    @Test
    void fundingWalletIdsAreDeterministicAndSixteenDistinct() {
        Set<UUID> ids = new HashSet<>();
        for (int shard = 0; shard < FundingWallets.COUNT; shard++) {
            UUID id = FundingWallets.walletIdForShard(shard);
            assertThat(id).isEqualTo(FundingWallets.walletIdForShard(shard));
            assertThat(FundingWallets.isFundingWalletId(id)).isTrue();
            ids.add(id);
        }
        assertThat(FundingWallets.COUNT).isEqualTo(16);
        assertThat(ids).hasSize(16);
        assertThat(FundingWallets.walletIdForShard(0)).hasToString("00000000-0000-0000-0000-000000000000");
        assertThat(FundingWallets.walletIdForShard(15)).hasToString("00000000-0000-0000-0000-00000000000f");
        assertThat(FundingWallets.isFundingWalletId(UUID.randomUUID())).isFalse();
    }

    @Test
    void shardSelectionIsDeterministicAndWithinRange() {
        for (int i = 0; i < 200; i++) {
            UUID target = UUID.randomUUID();
            UUID first = FundingWallets.walletIdFor(target);
            assertThat(FundingWallets.walletIdFor(target)).isEqualTo(first);
            assertThat(FundingWallets.isFundingWalletId(first)).isTrue();
        }
    }

    @Test
    void requestHashIsStableAndSensitiveToPayload() {
        UUID wallet = UUID.randomUUID();
        String hash = RequestHash.deposit(wallet, Money.ils(new BigDecimal("10")));

        assertThat(hash).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(RequestHash.deposit(wallet, Money.ils(new BigDecimal("10.0000")))).isEqualTo(hash);
        assertThat(RequestHash.deposit(wallet, Money.ils(new BigDecimal("10.0001")))).isNotEqualTo(hash);
        assertThat(RequestHash.deposit(UUID.randomUUID(), Money.ils(new BigDecimal("10")))).isNotEqualTo(hash);
    }
}
