package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

class DepositApiIntegrationTest extends AbstractApiIntegrationTest {

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void depositCreditsWalletAndReturnsPendingTransaction() {
        UUID wallet = createWalletId(uniqueCustomer());

        ResponseEntity<JsonNode> response = deposit(wallet, "100.50", UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode body = response.getBody();
        assertThat(body.path("walletId").asText()).isEqualTo(wallet.toString());
        assertThat(body.path("amount").decimalValue()).isEqualByComparingTo("100.5");
        assertThat(body.path("currency").asText()).isEqualTo("ILS");
        assertThat(body.path("status").asText()).isEqualTo("PENDING");
        assertThat(balanceOf(wallet)).isEqualByComparingTo("100.5");
    }

    @Test
    void depositWritesBalancedDoubleEntryAgainstAFundingWallet() {
        UUID wallet = createWalletId(uniqueCustomer());
        String txId = deposit(wallet, "40", UUID.randomUUID().toString()).getBody().path("transactionId").asText();

        List<Map<String, Object>> entries = jdbc.queryForList(
                "SELECT l.entry_type, l.amount, l.wallet_id, l.balance_after, w.wallet_type "
                        + "FROM ledger_entries l JOIN wallets w ON w.wallet_id = l.wallet_id "
                        + "WHERE l.transaction_id = ?::uuid ORDER BY l.entry_type", txId);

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
        String txId = deposit(wallet, "5", UUID.randomUUID().toString()).getBody().path("transactionId").asText();

        UUID expectedFunding = com.platform.core.domain.FundingWallets.walletIdFor(wallet);
        UUID actualFunding = jdbc.queryForObject(
                "SELECT source_wallet_id FROM transactions WHERE transaction_id = ?::uuid", UUID.class, txId);

        assertThat(actualFunding).isEqualTo(expectedFunding);
    }

    @Test
    void depositWritesOutboxEventInTheSameTransaction() {
        UUID wallet = createWalletId(uniqueCustomer());
        String txId = deposit(wallet, "7", UUID.randomUUID().toString()).getBody().path("transactionId").asText();

        List<Map<String, Object>> events = jdbc.queryForList(
                "SELECT event_type, status, aggregate_id, retry_count FROM outbox_events WHERE transaction_id = ?::uuid", txId);

        assertThat(events).hasSize(1);
        assertThat(events.get(0).get("event_type")).isEqualTo("DEPOSIT_CREATED");
        assertThat(events.get(0).get("status")).isEqualTo("PENDING");
        assertThat(events.get(0).get("aggregate_id").toString()).isEqualTo(wallet.toString());
    }

    @Test
    void missingIdempotencyKeyIsRejected() {
        UUID wallet = createWalletId(uniqueCustomer());

        ResponseEntity<JsonNode> response = deposit(wallet, "10", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        assertThat(balanceOf(wallet)).isEqualByComparingTo("0");
    }

    @Test
    void blankOrOversizedIdempotencyKeyIsRejected() {
        UUID wallet = createWalletId(uniqueCustomer());

        assertThat(deposit(wallet, "10", "  ").getBody().path("errorCode").asText()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        ResponseEntity<JsonNode> longKey = deposit(wallet, "10", "k".repeat(65));
        assertThat(longKey.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(longKey.getBody().path("errorCode").asText()).isEqualTo("INVALID_REQUEST");
    }

    @Test
    void duplicateDepositWithSameKeyAppliesFinancialEffectOnce() {
        UUID wallet = createWalletId(uniqueCustomer());
        String key = UUID.randomUUID().toString();

        ResponseEntity<JsonNode> first = deposit(wallet, "25", key);
        ResponseEntity<JsonNode> second = deposit(wallet, "25.0000", key);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody().path("transactionId").asText()).isEqualTo(first.getBody().path("transactionId").asText());
        assertThat(balanceOf(wallet)).isEqualByComparingTo("25");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries WHERE wallet_id = ?", Integer.class, wallet)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ?", Integer.class, wallet)).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentPayloadIsConflict() {
        UUID wallet = createWalletId(uniqueCustomer());
        String key = UUID.randomUUID().toString();
        deposit(wallet, "25", key);

        ResponseEntity<JsonNode> reused = deposit(wallet, "26", key);

        assertThat(reused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(reused.getBody().path("errorCode").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(balanceOf(wallet)).isEqualByComparingTo("25");
    }

    @Test
    void sameKeyOnDifferentWalletsIsIndependent() {
        UUID walletA = createWalletId(uniqueCustomer());
        UUID walletB = createWalletId(uniqueCustomer());
        String key = UUID.randomUUID().toString();

        assertThat(deposit(walletA, "1", key).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(deposit(walletB, "1", key).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void unknownWalletIsNotFoundAndFundingWalletCannotBeDepositedInto() {
        ResponseEntity<JsonNode> unknown = deposit(UUID.randomUUID(), "1", UUID.randomUUID().toString());
        ResponseEntity<JsonNode> funding = deposit(
                UUID.fromString("00000000-0000-0000-0000-000000000001"), "1", UUID.randomUUID().toString());

        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(funding.getStatusCode()).isIn(HttpStatus.NOT_FOUND, HttpStatus.UNPROCESSABLE_ENTITY);
    }

    @Test
    void invalidAmountsAreRejected() {
        UUID wallet = createWalletId(uniqueCustomer());

        for (String amount : new String[]{"0", "-5", "1.00001", "1000000000000"}) {
            ResponseEntity<JsonNode> response = deposit(wallet, amount, UUID.randomUUID().toString());
            assertThat(response.getStatusCode()).as("amount %s", amount).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        assertThat(post("/api/v1/wallets/" + wallet + "/deposits", "{}", UUID.randomUUID().toString()).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(balanceOf(wallet)).isEqualByComparingTo("0");
    }

    @Test
    void concurrentDepositsWithDistinctKeysNeverLoseUpdates() throws Exception {
        UUID wallet = createWalletId(uniqueCustomer());
        int threads = 24;

        runConcurrently(threads, i -> deposit(wallet, "10", UUID.randomUUID().toString()));

        assertThat(balanceOf(wallet)).isEqualByComparingTo("240");
        assertThat(ledgerSumOf(wallet)).isEqualByComparingTo("240");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries WHERE wallet_id = ?", Integer.class, wallet))
                .isEqualTo(threads);
    }

    @Test
    void concurrentDuplicateRequestsWithSameKeyApplyOnce() throws Exception {
        UUID wallet = createWalletId(uniqueCustomer());
        String key = UUID.randomUUID().toString();

        List<ResponseEntity<JsonNode>> responses = runConcurrently(16, i -> deposit(wallet, "10", key));

        Set<String> transactionIds = new HashSet<>();
        long created = responses.stream().filter(r -> r.getStatusCode() == HttpStatus.CREATED).count();
        for (ResponseEntity<JsonNode> response : responses) {
            assertThat(response.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.OK);
            transactionIds.add(response.getBody().path("transactionId").asText());
        }
        assertThat(created).isEqualTo(1);
        assertThat(transactionIds).hasSize(1);
        assertThat(balanceOf(wallet)).isEqualByComparingTo("10");
    }

    @Test
    void ledgerReconcilesWithBalancesAndPlatformSumsToZero() throws Exception {
        UUID wallet = createWalletId(uniqueCustomer());
        runConcurrently(12, i -> deposit(wallet, "3.3333", UUID.randomUUID().toString()));

        assertThat(balanceOf(wallet)).isEqualByComparingTo(ledgerSumOf(wallet));
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(balance), 0) FROM wallets", BigDecimal.class))
                .isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM ledger_entries", BigDecimal.class))
                .isEqualByComparingTo("0");
        Integer mismatches = jdbc.queryForObject(
                "SELECT COUNT(*) FROM wallets w WHERE w.balance <> COALESCE((SELECT SUM(amount) FROM ledger_entries l "
                        + "WHERE l.wallet_id = w.wallet_id), 0)", Integer.class);
        assertThat(mismatches).isZero();
    }

    @Test
    void recordsBoundedDomainMetrics() {
        UUID wallet = createWalletId(uniqueCustomer());
        String key = UUID.randomUUID().toString();
        double success = counter("DEPOSIT", "SUCCESS");
        double duplicate = counter("DEPOSIT", "DUPLICATE_SHORT_CIRCUIT");

        deposit(wallet, "1", key);
        deposit(wallet, "1", key);

        assertThat(counter("DEPOSIT", "SUCCESS")).isEqualTo(success + 1);
        assertThat(counter("DEPOSIT", "DUPLICATE_SHORT_CIRCUIT")).isEqualTo(duplicate + 1);
        assertThat(meterRegistry.find("payments.transactions.duration").tag("flow", "DEPOSIT").timer()).isNotNull();
    }

    private double counter(String flow, String outcome) {
        io.micrometer.core.instrument.Counter counter = meterRegistry.find("payments.transactions.total")
                .tag("flow", flow).tag("currency", "ILS").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    private interface Task {
        ResponseEntity<JsonNode> run(int index);
    }

    private List<ResponseEntity<JsonNode>> runConcurrently(int threads, Task task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int index = i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return task.run(index);
            }));
        }
        ready.await();
        go.countDown();
        List<ResponseEntity<JsonNode>> results = new ArrayList<>();
        for (Future<ResponseEntity<JsonNode>> future : futures) {
            results.add(future.get());
        }
        pool.shutdown();
        return results;
    }
}
