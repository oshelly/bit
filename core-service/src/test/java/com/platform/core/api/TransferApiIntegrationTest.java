package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** P2P transfer by recipient phone number through the real HTTP stack (runs at final verification, needs Docker). */
class TransferApiIntegrationTest extends AbstractTransferIntegrationTest {

    @Autowired
    private MeterRegistry meterRegistry;

    @Test
    void transferByPhoneMovesFundsWithAZeroSumLedgerAndOneOutboxEvent() {
        UUID source = fundedWallet("1000");
        UUID target = fundedWallet("0");
        double success = counter("payments.transactions.total", "flow", "P2P_TRANSFER", "currency", "ILS", "outcome", "SUCCESS");

        ResponseEntity<JsonNode> response = transfer(source, target, "250.25", UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode body = response.getBody();
        assertThat(body.path("status").asText()).isEqualTo("PENDING");
        assertThat(body.path("sourceWalletId").asText()).isEqualTo(source.toString());
        assertThat(body.path("targetWalletId").asText()).isEqualTo(target.toString());
        assertThat(balanceOf(source)).isEqualByComparingTo("749.75");
        assertThat(balanceOf(target)).isEqualByComparingTo("250.25");
        String txId = body.path("transactionId").asText();
        List<Map<String, Object>> entries = jdbc.queryForList(
                "SELECT amount FROM wallet.ledger_entries WHERE transaction_id = ?::uuid", txId);
        assertThat(entries).hasSize(2);
        assertThat(entries.stream().map(e -> (BigDecimal) e.get("amount")).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet.outbox_events WHERE event_type <> 'TRANSACTION_HISTORY_UPSERT' AND transaction_id = ?::uuid "
                + "AND event_type = 'TRANSFER_CREATED'", Integer.class, txId)).isEqualTo(1);
        assertThat(counter("payments.transactions.total", "flow", "P2P_TRANSFER", "currency", "ILS", "outcome", "SUCCESS"))
                .isEqualTo(success + 1);
    }

    @Test
    void localPhoneFormatResolvesTheSameRecipient() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        String local = "0" + phoneOfWallet(target).substring(4);

        ResponseEntity<JsonNode> response = transferToPhone(tokenOfWallet(source), local, "5", UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(balanceOf(target)).isEqualByComparingTo("5");
    }

    @Test
    void duplicateRequestReplaysAndKeyReuseWithAnotherAmountConflicts() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        String key = UUID.randomUUID().toString();

        ResponseEntity<JsonNode> first = transfer(source, target, "30", key);
        ResponseEntity<JsonNode> replay = transfer(source, target, "30.0000", key);
        ResponseEntity<JsonNode> reused = transfer(source, target, "31", key);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replay.getBody().path("transactionId").asText()).isEqualTo(first.getBody().path("transactionId").asText());
        assertThat(reused.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(reused.getBody().path("errorCode").asText()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
        assertThat(balanceOf(source)).isEqualByComparingTo("70");
    }

    @Test
    void businessRuleFailuresAreRejectedWithoutSideEffects() {
        UUID source = fundedWallet("10");
        UUID target = fundedWallet("0");

        ResponseEntity<JsonNode> self = transferToPhone(tokenOfWallet(source), phoneOfWallet(source), "1", UUID.randomUUID().toString());
        ResponseEntity<JsonNode> unknown = transferToPhone(tokenOfWallet(source), "+972590000000", "1", UUID.randomUUID().toString());
        ResponseEntity<JsonNode> broke = transfer(source, target, "10.0001", UUID.randomUUID().toString());
        ResponseEntity<JsonNode> noKey = transfer(source, target, "1", null);

        assertThat(self.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(self.getBody().path("errorCode").asText()).isEqualTo("SELF_TRANSFER_NOT_ALLOWED");
        assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(unknown.getBody().path("detail").asText()).contains("+972590000000");
        assertThat(broke.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(broke.getBody().path("errorCode").asText()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(noKey.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(balanceOf(source)).isEqualByComparingTo("10");
        assertThat(balanceOf(target)).isEqualByComparingTo("0");
    }

    @Test
    void theSenderIsTheJwtUserEvenWhenTheBodyNamesAnotherWallet() {
        UUID victim = fundedWallet("100");
        UUID attacker = fundedWallet("0");
        String body = "{\"sourceWalletId\":\"" + victim + "\",\"recipientPhoneNumber\":\"" + phoneOfWallet(attacker)
                + "\",\"amount\":10}";

        ResponseEntity<JsonNode> response = postAs(tokenOfWallet(attacker), "/api/v1/transfers", body, UUID.randomUUID().toString());

        // The attacker sends to their own number from their own empty wallet: a self-transfer, never the victim's money.
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(balanceOf(victim)).isEqualByComparingTo("100");
    }

    private double counter(String name, String... tags) {
        Counter counter = meterRegistry.find(name).tags(tags).counter();
        return counter == null ? 0 : counter.count();
    }
}
