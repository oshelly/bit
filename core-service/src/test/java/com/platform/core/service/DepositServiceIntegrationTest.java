package com.platform.core.service;

import com.platform.core.api.AbstractApiIntegrationTest;
import com.platform.core.domain.FundingWallets;
import com.platform.core.domain.Money;
import com.platform.core.domain.exception.ConflictException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.InvalidRequestException;
import com.platform.core.domain.exception.PlatformException;
import com.platform.core.domain.exception.ResourceNotFoundException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The public deposit endpoint is gone; DepositService is the internal credit path (initial funding, test funding).
 * These tests keep every financial invariant the endpoint tests used to pin.
 */
class DepositServiceIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    private MeterRegistry meterRegistry;

    private DepositResult credit(UUID wallet, String amount, String key) {
        return depositService.deposit(wallet, Money.ils(new BigDecimal(amount)), key);
    }

    private static ErrorCode codeOf(Throwable thrown) {
        return ((PlatformException) thrown).errorCode();
    }

    @Test
    void depositCreditsWalletAndCreatesAPendingTransaction() {
        UUID wallet = createWalletId(uniqueCustomer());

        DepositResult result = credit(wallet, "100.50", UUID.randomUUID().toString());

        assertThat(result.replayed()).isFalse();
        assertThat(result.transaction().targetWalletId()).isEqualTo(wallet);
        assertThat(result.transaction().amount().amount()).isEqualByComparingTo("100.5");
        assertThat(result.transaction().status().name()).isEqualTo("PENDING");
        assertThat(balanceOf(wallet)).isEqualByComparingTo("100.5");
    }

    @Test
    void depositWritesBalancedDoubleEntryAgainstAFundingWallet() {
        UUID wallet = createWalletId(uniqueCustomer());
        UUID txId = credit(wallet, "40", UUID.randomUUID().toString()).transaction().transactionId();

        List<Map<String, Object>> entries = jdbc.queryForList(
                "SELECT l.entry_type, l.amount, l.wallet_id, l.balance_after, w.wallet_type "
                        + "FROM wallet.ledger_entries l JOIN wallet.wallets w ON w.wallet_id = l.wallet_id "
                        + "WHERE l.transaction_id = ? ORDER BY l.entry_type", txId);

        assertThat(entries).hasSize(2);
        Map<String, Object> credit = entries.stream().filter(e -> e.get("entry_type").equals("CREDIT")).findFirst().orElseThrow();
        Map<String, Object> debit = entries.stream().filter(e -> e.get("entry_type").equals("DEBIT")).findFirst().orElseThrow();
        assertThat(credit.get("wallet_id").toString()).isEqualTo(wallet.toString());
        assertThat(credit.get("wallet_type")).isEqualTo("CUSTOMER");
        assertThat((BigDecimal) credit.get("amount")).isEqualByComparingTo("40");
        assertThat((BigDecimal) credit.get("balance_after")).isEqualByComparingTo("40");
        assertThat(debit.get("wallet_type")).isEqualTo("SYSTEM_FUNDING");
        assertThat((BigDecimal) debit.get("amount")).isEqualByComparingTo("-40");
        assertThat(((BigDecimal) credit.get("amount")).add((BigDecimal) debit.get("amount"))).isEqualByComparingTo("0");
    }

    @Test
    void depositUsesDeterministicFundingShardOfTheTargetWallet() {
        UUID wallet = createWalletId(uniqueCustomer());
        UUID txId = credit(wallet, "5", UUID.randomUUID().toString()).transaction().transactionId();

        UUID actualFunding = jdbc.queryForObject(
                "SELECT source_wallet_id FROM wallet.transactions WHERE transaction_id = ?", UUID.class, txId);

        assertThat(actualFunding).isEqualTo(FundingWallets.walletIdFor(wallet));
    }

    @Test
    void depositWritesOutboxEventInTheSameTransaction() {
        UUID wallet = createWalletId(uniqueCustomer());
        UUID txId = credit(wallet, "7", UUID.randomUUID().toString()).transaction().transactionId();

        List<Map<String, Object>> events = jdbc.queryForList(
                "SELECT event_type, status, aggregate_id FROM wallet.outbox_events WHERE event_type <> 'TRANSACTION_HISTORY_UPSERT' AND transaction_id = ?", txId);

        assertThat(events).hasSize(1);
        assertThat(events.get(0).get("event_type")).isEqualTo("DEPOSIT_CREATED");
        assertThat(events.get(0).get("status")).isEqualTo("PENDING");
        assertThat(events.get(0).get("aggregate_id").toString()).isEqualTo(wallet.toString());
    }

    @Test
    void missingBlankOrOversizedIdempotencyKeyIsRejected() {
        UUID wallet = createWalletId(uniqueCustomer());

        assertThatThrownBy(() -> credit(wallet, "10", null)).isInstanceOf(InvalidRequestException.class)
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REQUIRED));
        assertThatThrownBy(() -> credit(wallet, "10", "  ")).isInstanceOf(InvalidRequestException.class)
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REQUIRED));
        assertThatThrownBy(() -> credit(wallet, "10", "k".repeat(65))).isInstanceOf(InvalidRequestException.class)
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.INVALID_REQUEST));
        assertThat(balanceOf(wallet)).isEqualByComparingTo("0");
    }

    @Test
    void duplicateDepositWithSameKeyAppliesFinancialEffectOnce() {
        UUID wallet = createWalletId(uniqueCustomer());
        String key = UUID.randomUUID().toString();

        DepositResult first = credit(wallet, "25", key);
        DepositResult second = credit(wallet, "25.0000", key);

        assertThat(first.replayed()).isFalse();
        assertThat(second.replayed()).isTrue();
        assertThat(second.transaction().transactionId()).isEqualTo(first.transaction().transactionId());
        assertThat(balanceOf(wallet)).isEqualByComparingTo("25");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet.ledger_entries WHERE wallet_id = ?", Integer.class, wallet)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet.outbox_events WHERE event_type <> 'TRANSACTION_HISTORY_UPSERT' AND aggregate_id = ?", Integer.class, wallet)).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentPayloadIsConflict() {
        UUID wallet = createWalletId(uniqueCustomer());
        String key = UUID.randomUUID().toString();
        credit(wallet, "25", key);

        assertThatThrownBy(() -> credit(wallet, "26", key)).isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED));
        assertThat(balanceOf(wallet)).isEqualByComparingTo("25");
    }

    @Test
    void sameKeyOnDifferentWalletsIsIndependent() {
        UUID walletA = createWalletId(uniqueCustomer());
        UUID walletB = createWalletId(uniqueCustomer());
        String key = UUID.randomUUID().toString();

        assertThat(credit(walletA, "1", key).replayed()).isFalse();
        assertThat(credit(walletB, "1", key).replayed()).isFalse();
    }

    @Test
    void unknownWalletIsNotFoundAndFundingWalletCannotBeDepositedInto() {
        assertThatThrownBy(() -> credit(UUID.randomUUID(), "1", UUID.randomUUID().toString()))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> credit(UUID.fromString("00000000-0000-0000-0000-000000000001"), "1",
                UUID.randomUUID().toString())).isInstanceOf(PlatformException.class);
    }

    @Test
    void invalidAmountsAreRejected() {
        UUID wallet = createWalletId(uniqueCustomer());

        for (String amount : new String[] {"0", "-5", "1000000000000"}) {
            assertThatThrownBy(() -> credit(wallet, amount, UUID.randomUUID().toString()))
                    .as("amount %s", amount).isInstanceOf(InvalidRequestException.class);
        }
        assertThatThrownBy(() -> credit(wallet, "1.00001", UUID.randomUUID().toString()))
                .isInstanceOf(InvalidRequestException.class);
        assertThat(balanceOf(wallet)).isEqualByComparingTo("0");
    }

    @Test
    void concurrentDepositsWithDistinctKeysNeverLoseUpdates() throws Exception {
        UUID wallet = createWalletId(uniqueCustomer());
        int threads = 24;

        runConcurrently(threads, () -> credit(wallet, "10", UUID.randomUUID().toString()));

        assertThat(balanceOf(wallet)).isEqualByComparingTo("240");
        assertThat(ledgerSumOf(wallet)).isEqualByComparingTo("240");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet.ledger_entries WHERE wallet_id = ?", Integer.class, wallet))
                .isEqualTo(threads);
    }

    @Test
    void concurrentDuplicateRequestsWithSameKeyApplyOnce() throws Exception {
        UUID wallet = createWalletId(uniqueCustomer());
        String key = UUID.randomUUID().toString();

        List<DepositResult> results = runConcurrently(16, () -> credit(wallet, "10", key));

        Set<UUID> transactionIds = new HashSet<>();
        results.forEach(r -> transactionIds.add(r.transaction().transactionId()));
        assertThat(results.stream().filter(r -> !r.replayed()).count()).isEqualTo(1);
        assertThat(transactionIds).hasSize(1);
        assertThat(balanceOf(wallet)).isEqualByComparingTo("10");
    }

    @Test
    void ledgerReconcilesWithBalancesAndPlatformSumsToZero() throws Exception {
        UUID wallet = createWalletId(uniqueCustomer());
        BigDecimal driftBefore = fundingDrift(FundingWallets.walletIdFor(wallet));
        runConcurrently(12, () -> credit(wallet, "3.3333", UUID.randomUUID().toString()));

        assertThat(balanceOf(wallet)).isEqualByComparingTo(ledgerSumOf(wallet));
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(balance), 0) FROM wallet.wallets", BigDecimal.class))
                .isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM wallet.ledger_entries", BigDecimal.class))
                .isEqualByComparingTo("0");
        // The shared funding shard may carry raw ledger rows inserted by schema tests, so compare its drift, not its absolute state.
        assertThat(fundingDrift(FundingWallets.walletIdFor(wallet))).isEqualByComparingTo(driftBefore);
    }

    private BigDecimal fundingDrift(UUID fundingWallet) {
        return balanceOf(fundingWallet).subtract(ledgerSumOf(fundingWallet));
    }

    @Test
    void recordsBoundedDomainMetrics() {
        UUID wallet = createWalletId(uniqueCustomer());
        String key = UUID.randomUUID().toString();
        double success = counter("DEPOSIT", "SUCCESS");
        double duplicate = counter("DEPOSIT", "DUPLICATE_SHORT_CIRCUIT");

        credit(wallet, "1", key);
        credit(wallet, "1", key);

        assertThat(counter("DEPOSIT", "SUCCESS")).isEqualTo(success + 1);
        assertThat(counter("DEPOSIT", "DUPLICATE_SHORT_CIRCUIT")).isEqualTo(duplicate + 1);
        assertThat(meterRegistry.find("payments.transactions.duration").tag("flow", "DEPOSIT").timer()).isNotNull();
    }

    private double counter(String flow, String outcome) {
        Counter counter = meterRegistry.find("payments.transactions.total")
                .tag("flow", flow).tag("currency", "ILS").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    private <T> List<T> runConcurrently(int threads, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return task.call();
            }));
        }
        ready.await();
        go.countDown();
        List<T> results = new ArrayList<>();
        for (Future<T> future : futures) {
            results.add(future.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();
        return results;
    }
}
