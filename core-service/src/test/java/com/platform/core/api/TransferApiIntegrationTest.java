package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import com.platform.core.domain.DailyLimit;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TransferApiIntegrationTest extends AbstractTransferIntegrationTest {

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void transferMovesFundsWritesBalancedLedgerAndOutboxAndCountsTowardTheLimit() {
        UUID source = fundedWallet("1000");
        UUID target = fundedWallet("0");

        ResponseEntity<JsonNode> response = transfer(source, target, "250.25", UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode body = response.getBody();
        assertThat(body.path("status").asText()).isEqualTo("PENDING");
        assertThat(body.path("sourceWalletId").asText()).isEqualTo(source.toString());
        assertThat(body.path("targetWalletId").asText()).isEqualTo(target.toString());
        assertThat(body.path("amount").decimalValue()).isEqualByComparingTo("250.25");
        assertThat(balanceOf(source)).isEqualByComparingTo("749.75");
        assertThat(balanceOf(target)).isEqualByComparingTo("250.25");

        String txId = body.path("transactionId").asText();
        List<Map<String, Object>> entries = jdbc.queryForList(
                "SELECT entry_type, amount, wallet_id, balance_after FROM ledger_entries WHERE transaction_id = ?::uuid", txId);
        assertThat(entries).hasSize(2);
        Map<String, Object> debit = entries.stream().filter(e -> e.get("entry_type").equals("DEBIT")).findFirst().orElseThrow();
        Map<String, Object> credit = entries.stream().filter(e -> e.get("entry_type").equals("CREDIT")).findFirst().orElseThrow();
        assertThat(debit.get("wallet_id").toString()).isEqualTo(source.toString());
        assertThat((BigDecimal) debit.get("amount")).isEqualByComparingTo("-250.25");
        assertThat((BigDecimal) debit.get("balance_after")).isEqualByComparingTo("749.75");
        assertThat(credit.get("wallet_id").toString()).isEqualTo(target.toString());
        assertThat((BigDecimal) credit.get("balance_after")).isEqualByComparingTo("250.25");
        assertThat(jdbc.queryForObject("SELECT event_type FROM outbox_events WHERE transaction_id = ?::uuid",
                String.class, txId)).isEqualTo("TRANSFER_CREATED");
        assertThat(usedUnits(source)).isEqualTo(2_502_500L);
        assertThat(usedUnits(target)).isZero();
    }

    @Test
    void dailyLimitCounterIsKeyedByTheSourceWalletTimeZone() {
        // Kiritimati (UTC+14) and Pago Pago (UTC-11) are 25 hours apart: their local dates always differ.
        ZoneId ahead = ZoneId.of("Pacific/Kiritimati");
        ZoneId behind = ZoneId.of("Pacific/Pago_Pago");
        UUID aheadSource = fundedWallet("100", ahead.getId());
        UUID behindSource = fundedWallet("100", behind.getId());
        UUID target = fundedWallet("0");

        transfer(aheadSource, target, "10", UUID.randomUUID().toString());
        transfer(behindSource, target, "20", UUID.randomUUID().toString());

        assertThat(usedUnits(aheadSource, ahead)).isEqualTo(100_000L);
        assertThat(usedUnits(behindSource, behind)).isEqualTo(200_000L);
        String aheadDay = DailyLimit.keyFor(aheadSource, ahead, clock.instant()).replaceAll(".*:", "");
        String behindDay = DailyLimit.keyFor(behindSource, behind, clock.instant()).replaceAll(".*:", "");
        assertThat(aheadDay).isNotEqualTo(behindDay);
    }

    @Test
    void transferBetweenWalletsOfDifferentTimeZonesCountsOnlyAgainstTheSourceZone() {
        ZoneId sourceZone = ZoneId.of("Asia/Tokyo");
        UUID source = fundedWallet("100", sourceZone.getId());
        UUID target = fundedWallet("0", "America/New_York");

        ResponseEntity<JsonNode> response = transfer(source, target, "30", UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(usedUnits(source, sourceZone)).isEqualTo(300_000L);
        assertThat(usedUnits(target, ZoneId.of("America/New_York"))).isZero();
    }

    @Test
    void duplicateRequestReturnsStoredResultAndAppliesTheEffectOnce() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        String key = UUID.randomUUID().toString();

        ResponseEntity<JsonNode> first = transfer(source, target, "30", key);
        ResponseEntity<JsonNode> second = transfer(source, target, "30.0000", key);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody().path("transactionId").asText()).isEqualTo(first.getBody().path("transactionId").asText());
        assertThat(balanceOf(source)).isEqualByComparingTo("70");
        assertThat(balanceOf(target)).isEqualByComparingTo("30");
        assertThat(usedUnits(source)).isEqualTo(300_000L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'TRANSFER_CREATED'", Integer.class, source)).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentPayloadIsConflict() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        String key = UUID.randomUUID().toString();
        transfer(source, target, "30", key);

        ResponseEntity<JsonNode> reused = transfer(source, target, "31", key);

        assertThat(reused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(reused.getBody().path("errorCode").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(balanceOf(source)).isEqualByComparingTo("70");
    }

    @Test
    void missingIdempotencyKeyIsRejected() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");

        ResponseEntity<JsonNode> response = transfer(source, target, "10", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
    }

    @Test
    void insufficientFundsIsRejectedWithoutAnySideEffect() {
        UUID source = fundedWallet("10");
        UUID target = fundedWallet("0");

        ResponseEntity<JsonNode> response = transfer(source, target, "10.0001", UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(balanceOf(source)).isEqualByComparingTo("10");
        assertThat(balanceOf(target)).isEqualByComparingTo("0");
        assertThat(usedUnits(source)).isZero();
        assertThat(transactionCountInitiatedBy(source)).isEqualTo(1); // only the funding deposit remains
    }

    @Test
    void selfTransferUnknownWalletsAndFundingWalletsAreRejected() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        UUID funding = UUID.fromString("00000000-0000-0000-0000-000000000002");

        ResponseEntity<JsonNode> self = transfer(source, source, "1", UUID.randomUUID().toString());
        ResponseEntity<JsonNode> unknownTarget = transfer(source, UUID.randomUUID(), "1", UUID.randomUUID().toString());
        ResponseEntity<JsonNode> unknownSource = transfer(UUID.randomUUID(), target, "1", UUID.randomUUID().toString());
        ResponseEntity<JsonNode> fundingTarget = transfer(source, funding, "1", UUID.randomUUID().toString());
        ResponseEntity<JsonNode> fundingSource = transfer(funding, target, "1", UUID.randomUUID().toString());

        assertThat(self.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(self.getBody().path("errorCode").asText()).isEqualTo("BUSINESS_RULE_VIOLATION");
        assertThat(unknownTarget.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        // Ownership is checked before existence, so an unknown or funding source is a 403 (never reveals existence).
        assertThat(unknownSource.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(fundingTarget.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(fundingSource.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
    }

    @Test
    void invalidAmountsAndBodiesAreRejected() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");

        for (String amount : new String[]{"0", "-5", "1.00001", "1000000000000"}) {
            assertThat(transfer(source, target, amount, UUID.randomUUID().toString()).getStatusCode())
                    .as("amount %s", amount).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        assertThat(postAs(tokenOfWallet(source), "/api/v1/transfers", "{}", UUID.randomUUID().toString()).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
    }

    @Test
    void dailyLimitRejectsTheTransferThatWouldExceedFiveThousandIls() {
        UUID source = fundedWallet("6000");
        UUID target = fundedWallet("0");

        assertThat(transfer(source, target, "5000", UUID.randomUUID().toString()).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        ResponseEntity<JsonNode> rejected = transfer(source, target, "0.0001", UUID.randomUUID().toString());

        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(rejected.getBody().path("errorCode").asText()).isEqualTo("DAILY_LIMIT_EXCEEDED");
        assertThat(balanceOf(source)).isEqualByComparingTo("1000");
        assertThat(usedUnits(source)).isEqualTo(50_000_000L);
    }

    @Test
    void depositsDoNotCountTowardTheDailyLimit() {
        UUID source = fundedWallet("9000");
        UUID target = fundedWallet("0");

        assertThat(usedUnits(source)).isZero();
        assertThat(transfer(source, target, "5000", UUID.randomUUID().toString()).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void retryOfACompletedTransferStillReturnsOkAfterTheLimitIsReached() {
        UUID source = fundedWallet("6000");
        UUID target = fundedWallet("0");
        String key = UUID.randomUUID().toString();
        ResponseEntity<JsonNode> first = transfer(source, target, "5000", key);

        ResponseEntity<JsonNode> retry = transfer(source, target, "5000", key);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(retry.getBody().path("transactionId").asText()).isEqualTo(first.getBody().path("transactionId").asText());
        assertThat(usedUnits(source)).isEqualTo(50_000_000L);
    }

    @Test
    void gateRejectionsAndTransfersAreCountedWithBoundedTags() {
        UUID source = fundedWallet("6000");
        UUID target = fundedWallet("0");
        double success = counter("payments.transactions.total", "flow", "P2P_TRANSFER", "currency", "ILS", "outcome", "SUCCESS");
        double rejections = counter("payments.limit.gate.rejections.total", "flow", "P2P_TRANSFER");
        double limitOutcome = counter("payments.transactions.total", "flow", "P2P_TRANSFER", "currency", "ILS",
                "outcome", "DAILY_LIMIT_EXCEEDED");

        transfer(source, target, "5000", UUID.randomUUID().toString());
        transfer(source, target, "1", UUID.randomUUID().toString());

        assertThat(counter("payments.transactions.total", "flow", "P2P_TRANSFER", "currency", "ILS", "outcome", "SUCCESS"))
                .isEqualTo(success + 1);
        assertThat(counter("payments.limit.gate.rejections.total", "flow", "P2P_TRANSFER")).isEqualTo(rejections + 1);
        assertThat(counter("payments.transactions.total", "flow", "P2P_TRANSFER", "currency", "ILS",
                "outcome", "DAILY_LIMIT_EXCEEDED")).isEqualTo(limitOutcome + 1);
        assertThat(meterRegistry.find("payments.transactions.duration").tag("flow", "P2P_TRANSFER").timer()).isNotNull();
    }

    private double counter(String name, String... tags) {
        Counter counter = meterRegistry.find(name).tags(tags).counter();
        return counter == null ? 0 : counter.count();
    }
}
