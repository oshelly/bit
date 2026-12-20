package com.platform.core.service;

import com.platform.core.RejectingSettlementPolicy;
import com.platform.core.SettlementTestConfig;
import com.platform.core.api.AbstractTransferIntegrationTest;
import com.platform.core.domain.exception.ResourceNotFoundException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(SettlementTestConfig.class)
class SettlementServiceIntegrationTest extends AbstractTransferIntegrationTest {

    @Autowired
    private SettlementService settlement;

    @Autowired
    private RejectingSettlementPolicy policy;

    @Autowired
    private MeterRegistry meters;

    private String status(String txId) {
        return jdbc.queryForObject("SELECT status FROM transactions WHERE transaction_id = ?::uuid", String.class, txId);
    }

    private String txId(org.springframework.http.ResponseEntity<com.fasterxml.jackson.databind.JsonNode> response) {
        return response.getBody().path("transactionId").asText();
    }

    private int reversalCount(String originalTxId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE reverses_transaction_id = ?::uuid",
                Integer.class, originalTxId);
    }

    private double blockedCount() {
        Counter counter = meters.find("payments.settlement.reversal.blocked").counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void acceptedSettlementCompletesThePendingTransactionAndIsIdempotent() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        String tx = txId(transfer(source, target, "40", UUID.randomUUID().toString()));

        assertThat(settlement.settle(UUID.fromString(tx))).isEqualTo(SettlementOutcome.COMPLETED);
        assertThat(settlement.settle(UUID.fromString(tx))).isEqualTo(SettlementOutcome.ALREADY_SETTLED);

        assertThat(status(tx)).isEqualTo("COMPLETED");
        assertThat(balanceOf(source)).isEqualByComparingTo("60");
        assertThat(balanceOf(target)).isEqualByComparingTo("40");
    }

    @Test
    void rejectedTransferIsMarkedFailedAndReversedWithCompensatingLedgerEntries() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        String tx = txId(transfer(source, target, "40", UUID.randomUUID().toString()));
        long usedBefore = usedUnits(source);
        policy.reject(UUID.fromString(tx));

        assertThat(settlement.settle(UUID.fromString(tx))).isEqualTo(SettlementOutcome.REVERSED);

        assertThat(status(tx)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT failure_reason FROM transactions WHERE transaction_id = ?::uuid",
                String.class, tx)).isEqualTo("SETTLEMENT_REJECTED");
        assertThat(reversalCount(tx)).isEqualTo(1);
        String reversalId = jdbc.queryForObject(
                "SELECT transaction_id::text FROM transactions WHERE reverses_transaction_id = ?::uuid", String.class, tx);
        assertThat(status(reversalId)).isEqualTo("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT transaction_type FROM transactions WHERE transaction_id = ?::uuid",
                String.class, reversalId)).isEqualTo("REVERSAL");
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
        assertThat(balanceOf(target)).isEqualByComparingTo("0");
        assertThat(ledgerSumOf(source)).isEqualByComparingTo(balanceOf(source));
        assertThat(ledgerSumOf(target)).isEqualByComparingTo(balanceOf(target));
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM ledger_entries WHERE transaction_id = ?::uuid",
                BigDecimal.class, reversalId)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries WHERE transaction_id = ?::uuid",
                Integer.class, reversalId)).isEqualTo(2);
        // The daily limit is intentionally NOT refunded.
        assertThat(usedUnits(source)).isEqualTo(usedBefore);
    }

    @Test
    void redeliveryOfARejectedSettlementDoesNotReverseTwice() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        String tx = txId(transfer(source, target, "40", UUID.randomUUID().toString()));
        policy.reject(UUID.fromString(tx));

        settlement.settle(UUID.fromString(tx));
        assertThat(settlement.settle(UUID.fromString(tx))).isEqualTo(SettlementOutcome.ALREADY_SETTLED);

        assertThat(reversalCount(tx)).isEqualTo(1);
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
    }

    @Test
    void reversalSucceedsWhenTheRecipientHoldsExactlyTheTransferredAmount() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        String tx = txId(transfer(source, target, "100", UUID.randomUUID().toString()));
        policy.reject(UUID.fromString(tx));

        assertThat(settlement.settle(UUID.fromString(tx))).isEqualTo(SettlementOutcome.REVERSED);

        assertThat(balanceOf(source)).isEqualByComparingTo("100");
        assertThat(balanceOf(target)).isEqualByComparingTo("0");
    }

    @Test
    void reversalIsBlockedAndNothingChangesWhenTheRecipientAlreadySpentTheFunds() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        UUID third = fundedWallet("0");
        String tx = txId(transfer(source, target, "100", UUID.randomUUID().toString()));
        transfer(target, third, "70", UUID.randomUUID().toString());
        policy.reject(UUID.fromString(tx));
        double blockedBefore = blockedCount();

        assertThat(settlement.settle(UUID.fromString(tx))).isEqualTo(SettlementOutcome.REVERSAL_BLOCKED);

        assertThat(status(tx)).isEqualTo("PENDING");
        assertThat(reversalCount(tx)).isZero();
        assertThat(balanceOf(source)).isEqualByComparingTo("0");
        assertThat(balanceOf(target)).isEqualByComparingTo("30");
        assertThat(blockedCount()).isEqualTo(blockedBefore + 1);
    }

    @Test
    void rejectedDepositIsNeverReversedAndIsReportedAsBlocked() {
        UUID wallet = createWalletId(uniqueCustomer());
        String tx = txId(deposit(wallet, "50", UUID.randomUUID().toString()));
        policy.reject(UUID.fromString(tx));

        assertThat(settlement.settle(UUID.fromString(tx))).isEqualTo(SettlementOutcome.REVERSAL_BLOCKED);

        assertThat(status(tx)).isEqualTo("PENDING");
        assertThat(balanceOf(wallet)).isEqualByComparingTo("50");
    }

    @Test
    void unknownTransactionIsReportedAsNotFound() {
        assertThatThrownBy(() -> settlement.settle(UUID.randomUUID())).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void concurrentDuplicateDeliveriesProduceExactlyOneReversal() throws Exception {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        String tx = txId(transfer(source, target, "40", UUID.randomUUID().toString()));
        policy.reject(UUID.fromString(tx));

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<SettlementOutcome>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Callable<SettlementOutcome> task = () -> settlement.settle(UUID.fromString(tx));
            futures.add(pool.submit(task));
        }
        List<SettlementOutcome> outcomes = new ArrayList<>();
        for (Future<SettlementOutcome> future : futures) {
            outcomes.add(future.get(60, TimeUnit.SECONDS));
        }
        pool.shutdown();

        assertThat(outcomes).filteredOn(o -> o == SettlementOutcome.REVERSED).hasSize(1);
        assertThat(outcomes).filteredOn(o -> o == SettlementOutcome.ALREADY_SETTLED).hasSize(threads - 1);
        assertThat(reversalCount(tx)).isEqualTo(1);
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
        assertThat(balanceOf(target)).isEqualByComparingTo("0");
    }
}
