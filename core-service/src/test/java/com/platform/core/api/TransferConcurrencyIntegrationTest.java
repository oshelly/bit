package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TransferConcurrencyIntegrationTest extends AbstractTransferIntegrationTest {

    @Test
    void opposingTransfersBetweenTwoWalletsNeverDeadlock() throws Exception {
        UUID a = fundedWallet("1000");
        UUID b = fundedWallet("1000");
        int threads = 32;

        List<ResponseEntity<JsonNode>> responses = runConcurrently(threads, i ->
                i % 2 == 0
                        ? transfer(a, b, "10", UUID.randomUUID().toString())
                        : transfer(b, a, "10", UUID.randomUUID().toString()));

        assertThat(count(responses, 201)).isEqualTo(threads);
        assertThat(balanceOf(a)).isEqualByComparingTo("1000");
        assertThat(balanceOf(b)).isEqualByComparingTo("1000");
        assertThat(ledgerSumOf(a)).isEqualByComparingTo(balanceOf(a));
        assertThat(ledgerSumOf(b)).isEqualByComparingTo(balanceOf(b));
        assertThat(usedUnits(a)).isEqualTo(16 * 100_000L);
        assertThat(usedUnits(b)).isEqualTo(16 * 100_000L);
    }

    @Test
    void draining_aWalletNeverProducesANegativeBalanceOrLostUpdate() throws Exception {
        UUID source = fundedWallet("100");
        int threads = 30;
        UUID[] targets = new UUID[threads];
        for (int i = 0; i < threads; i++) {
            targets[i] = fundedWallet("0");
        }

        List<ResponseEntity<JsonNode>> responses = runConcurrently(threads, i ->
                transfer(source, targets[i], "10", UUID.randomUUID().toString()));

        assertThat(count(responses, 201)).isEqualTo(10);
        assertThat(count(responses, 422)).isEqualTo(20);
        assertThat(countWithErrorCode(responses, "INSUFFICIENT_FUNDS")).isEqualTo(20);
        assertThat(balanceOf(source)).isEqualByComparingTo("0");
        assertThat(ledgerSumOf(source)).isEqualByComparingTo("0");
        BigDecimal received = BigDecimal.ZERO;
        for (UUID target : targets) {
            received = received.add(balanceOf(target));
        }
        assertThat(received).isEqualByComparingTo("100");
        assertThat(usedUnits(source)).isEqualTo(1_000_000L);
    }

    @Test
    void parallelTransfersNeverExceedTheDailyLimitAndTheCounterMatchesTheLedger() throws Exception {
        UUID source = fundedWallet("10000");
        UUID target = fundedWallet("0");
        int threads = 24;

        List<ResponseEntity<JsonNode>> responses = runConcurrently(threads, i ->
                transfer(source, target, "400", UUID.randomUUID().toString()));

        assertThat(count(responses, 201)).isEqualTo(12);
        assertThat(count(responses, 422)).isEqualTo(12);
        assertThat(countWithErrorCode(responses, "DAILY_LIMIT_EXCEEDED")).isEqualTo(12);
        assertThat(balanceOf(source)).isEqualByComparingTo("5200");
        assertThat(balanceOf(target)).isEqualByComparingTo("4800");
        assertThat(usedUnits(source)).isEqualTo(48_000_000L);
        BigDecimal debited = jdbc.queryForObject(
                "SELECT COALESCE(-SUM(l.amount), 0) FROM ledger_entries l JOIN transactions t "
                        + "ON t.transaction_id = l.transaction_id WHERE l.wallet_id = ? AND t.transaction_type = 'TRANSFER' "
                        + "AND l.entry_type = 'DEBIT'", BigDecimal.class, source);
        assertThat(debited).isEqualByComparingTo("4800");
    }

    @Test
    void parallelDuplicateRequestsWithTheSameKeyApplyOnce() throws Exception {
        UUID source = fundedWallet("1000");
        UUID target = fundedWallet("0");
        String key = UUID.randomUUID().toString();

        List<ResponseEntity<JsonNode>> responses = runConcurrently(16, i -> transfer(source, target, "100", key));

        Set<String> transactionIds = new HashSet<>();
        for (ResponseEntity<JsonNode> response : responses) {
            assertThat(response.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.OK);
            transactionIds.add(response.getBody().path("transactionId").asText());
        }
        assertThat(count(responses, 201)).isEqualTo(1);
        assertThat(transactionIds).hasSize(1);
        assertThat(balanceOf(source)).isEqualByComparingTo("900");
        assertThat(balanceOf(target)).isEqualByComparingTo("100");
        assertThat(usedUnits(source)).isEqualTo(1_000_000L);
    }

    @Test
    void platformInvariantsHoldAfterConcurrentActivity() throws Exception {
        UUID a = fundedWallet("500");
        UUID b = fundedWallet("500");
        runConcurrently(20, i -> i % 2 == 0
                ? transfer(a, b, "7.5", UUID.randomUUID().toString())
                : transfer(b, a, "3.25", UUID.randomUUID().toString()));

        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(balance), 0) FROM wallets", BigDecimal.class))
                .isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM ledger_entries", BigDecimal.class))
                .isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM wallets w WHERE w.balance <> COALESCE((SELECT SUM(amount) FROM ledger_entries l "
                        + "WHERE l.wallet_id = w.wallet_id), 0)", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallets WHERE wallet_type = 'CUSTOMER' AND balance < 0",
                Integer.class)).isZero();
    }
}
