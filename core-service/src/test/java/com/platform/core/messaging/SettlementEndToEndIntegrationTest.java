package com.platform.core.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.core.OutboxFixture;
import com.platform.core.RejectingSettlementPolicy;
import com.platform.core.SettlementTestConfig;
import com.platform.core.api.AbstractTransferIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Live wiring: scheduled sweeper and Kafka consumer, driven only through the public REST API. */
@Import(SettlementTestConfig.class)
@TestPropertySource(properties = {
        "platform.outbox.sweeper.enabled=true",
        "platform.outbox.poll-interval=100ms",
        "platform.settlement.consumer.enabled=true",
        "spring.kafka.consumer.auto-offset-reset=latest",
        "spring.kafka.consumer.group-id=settlement-e2e"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SettlementEndToEndIntegrationTest extends AbstractTransferIntegrationTest {

    @Autowired
    private RejectingSettlementPolicy policy;

    @Autowired
    private org.springframework.kafka.config.KafkaListenerEndpointRegistry registry;

    @BeforeEach
    void isolate() throws Exception {
        for (org.springframework.kafka.listener.MessageListenerContainer container : registry.getListenerContainers()) {
            if (container.isRunning()) { // the provisioning consumer is disabled in these tests
                org.springframework.kafka.test.utils.ContainerTestUtils.waitForAssignment(container, 6);
            }
        }
        // Rows left by other test classes may reference state this test does not control.
        OutboxFixture.neutralizeExistingPendingEvents(jdbc);
    }

    /** The transaction row as JSON (the transaction read API now lives in history-service). */
    private JsonNode transaction(String id) {
        java.util.Map<String, Object> row = jdbc.queryForMap(
                "SELECT transaction_type, status, failure_reason, reverses_transaction_id FROM wallet.transactions "
                        + "WHERE transaction_id = ?::uuid", id);
        com.fasterxml.jackson.databind.node.ObjectNode node = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        node.put("type", String.valueOf(row.get("transaction_type")));
        node.put("status", String.valueOf(row.get("status")));
        node.put("failureReason", row.get("failure_reason") == null ? "" : row.get("failure_reason").toString());
        node.put("reversesTransactionId", row.get("reverses_transaction_id") == null ? "" : row.get("reverses_transaction_id").toString());
        return node;
    }

    private void awaitApiStatus(String id, String expected) {
        await().atMost(Duration.ofSeconds(40)).untilAsserted(() ->
                assertThat(transaction(id).path("status").asText()).isEqualTo(expected));
    }

    @Test
    void depositThenTransferBecomeCompletedWithoutAnyManualTrigger() {
        UUID source = createWalletId(uniqueCustomer());
        UUID target = createWalletId(uniqueCustomer());
        String depositTx = deposit(source, "100", UUID.randomUUID().toString()).getBody().path("transactionId").asText();
        String transferTx = transfer(source, target, "30", UUID.randomUUID().toString()).getBody().path("transactionId").asText();

        awaitApiStatus(depositTx, "COMPLETED");
        awaitApiStatus(transferTx, "COMPLETED");

        assertThat(balanceOf(source)).isEqualByComparingTo("70");
        assertThat(balanceOf(target)).isEqualByComparingTo("30");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet.outbox_events WHERE event_type <> 'TRANSACTION_HISTORY_UPSERT' AND transaction_id = ?::uuid AND status = 'PUBLISHED'",
                Integer.class, transferTx)).isEqualTo(1);
    }

    @Test
    void rejectedSettlementShowsFailedOriginalAndCompletedReversalThroughTheApi() {
        UUID source = createWalletId(uniqueCustomer());
        UUID target = createWalletId(uniqueCustomer());
        deposit(source, "100", UUID.randomUUID().toString());
        policy.rejectAllTransfersTo(target);
        String transferTx = transfer(source, target, "30", UUID.randomUUID().toString()).getBody().path("transactionId").asText();

        awaitApiStatus(transferTx, "FAILED");

        String reversalId = jdbc.queryForObject(
                "SELECT transaction_id::text FROM wallet.transactions WHERE reverses_transaction_id = ?::uuid", String.class, transferTx);
        JsonNode reversal = transaction(reversalId);
        assertThat(reversal.path("type").asText()).isEqualTo("REVERSAL");
        assertThat(reversal.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(reversal.path("reversesTransactionId").asText()).isEqualTo(transferTx);
        assertThat(transaction(transferTx).path("failureReason").asText()).isEqualTo("SETTLEMENT_REJECTED");
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
        assertThat(balanceOf(target)).isEqualByComparingTo("0");
    }
}
