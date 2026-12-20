package com.platform.core.messaging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.platform.core.RejectingSettlementPolicy;
import com.platform.core.SettlementTestConfig;
import com.platform.core.api.AbstractTransferIntegrationTest;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Real Kafka, real consumer, manual sweeps. The context is discarded afterwards so its consumer cannot settle
 * transactions that belong to other test classes.
 */
@Import(SettlementTestConfig.class)
@TestPropertySource(properties = {
        "platform.outbox.sweeper.enabled=false",
        "platform.settlement.consumer.enabled=true",
        "spring.kafka.consumer.auto-offset-reset=latest",
        "spring.kafka.consumer.group-id=settlement-it"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SettlementConsumerIntegrationTest extends AbstractTransferIntegrationTest {

    private static final String TOPIC = "transactions.settlement";
    private static final String DLT = "transactions.settlement.dlt";

    @Autowired
    private OutboxSweeper sweeper;

    @Autowired
    private RejectingSettlementPolicy policy;

    @Autowired
    private KafkaListenerEndpointRegistry registry;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private MeterRegistry meters;

    @BeforeEach
    void consumerIsAssignedAndOutboxIsIsolated() throws Exception {
        for (MessageListenerContainer container : registry.getListenerContainers()) {
            ContainerTestUtils.waitForAssignment(container, 6);
        }
        com.platform.core.OutboxFixture.neutralizeExistingPendingEvents(jdbc);
    }

    private String txId(ResponseEntity<JsonNode> response) {
        return response.getBody().path("transactionId").asText();
    }

    private String status(String txId) {
        return jdbc.queryForObject("SELECT status FROM transactions WHERE transaction_id = ?::uuid", String.class, txId);
    }

    private void awaitStatus(String txId, String expected) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(status(txId)).isEqualTo(expected));
    }

    private double counter(String name, String... tags) {
        Counter counter = meters.find(name).tags(tags).counter();
        return counter == null ? 0 : counter.count();
    }

    private int reversalCount(String originalTxId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE reverses_transaction_id = ?::uuid",
                Integer.class, originalTxId);
    }

    private int ledgerRows(String txId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries WHERE transaction_id = ?::uuid", Integer.class, txId);
    }

    /** Re-sends an already published event to the topic: same key, payload, and event-id header. */
    private void redeliver(String walletKey, String txId) {
        ConsumerRecord<String, String> original = TopicReader.awaitRecords(TOPIC, walletKey, 1, Duration.ofSeconds(15))
                .stream().filter(r -> r.value().contains(txId)).findFirst().orElseThrow();
        org.apache.kafka.clients.producer.ProducerRecord<String, String> copy =
                new org.apache.kafka.clients.producer.ProducerRecord<>(TOPIC, original.key(), original.value());
        original.headers().forEach(h -> copy.headers().add(h.key(), h.value()));
        kafkaTemplate.send(copy).join();
    }

    @Test
    void acceptedEventsCompleteDepositAndTransfer() {
        UUID source = createWalletId(uniqueCustomer());
        String depositTx = txId(deposit(source, "100", UUID.randomUUID().toString()));
        UUID target = createWalletId(uniqueCustomer());
        String transferTx = txId(transfer(source, target, "40", UUID.randomUUID().toString()));

        sweeper.sweepOnce();

        awaitStatus(depositTx, "COMPLETED");
        awaitStatus(transferTx, "COMPLETED");
        assertThat(balanceOf(source)).isEqualByComparingTo("60");
        assertThat(balanceOf(target)).isEqualByComparingTo("40");
    }

    @Test
    void redeliveredEventIsAnIdempotentNoOp() {
        UUID source = createWalletId(uniqueCustomer());
        deposit(source, "100", UUID.randomUUID().toString());
        UUID target = createWalletId(uniqueCustomer());
        String transferTx = txId(transfer(source, target, "40", UUID.randomUUID().toString()));
        sweeper.sweepOnce();
        awaitStatus(transferTx, "COMPLETED");
        int ledgerBefore = ledgerRows(transferTx);
        double alreadySettled = counter("payments.settlement.total", "outcome", "ALREADY_SETTLED");

        redeliver(source.toString(), transferTx);

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(counter("payments.settlement.total", "outcome", "ALREADY_SETTLED")).isGreaterThan(alreadySettled));
        assertThat(status(transferTx)).isEqualTo("COMPLETED");
        assertThat(ledgerRows(transferTx)).isEqualTo(ledgerBefore);
        assertThat(balanceOf(source)).isEqualByComparingTo("60");
        assertThat(balanceOf(target)).isEqualByComparingTo("40");
    }

    @Test
    void rejectedSettlementIsReversedAndRedeliveryDoesNotReverseAgain() {
        UUID source = createWalletId(uniqueCustomer());
        deposit(source, "100", UUID.randomUUID().toString());
        UUID target = createWalletId(uniqueCustomer());
        String transferTx = txId(transfer(source, target, "40", UUID.randomUUID().toString()));
        long usedBefore = usedUnits(source);
        policy.reject(UUID.fromString(transferTx));

        sweeper.sweepOnce();
        awaitStatus(transferTx, "FAILED");

        assertThat(reversalCount(transferTx)).isEqualTo(1);
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
        assertThat(balanceOf(target)).isEqualByComparingTo("0");
        assertThat(usedUnits(source)).isEqualTo(usedBefore);

        double alreadySettled = counter("payments.settlement.total", "outcome", "ALREADY_SETTLED");
        redeliver(source.toString(), transferTx);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(counter("payments.settlement.total", "outcome", "ALREADY_SETTLED")).isGreaterThan(alreadySettled));
        assertThat(reversalCount(transferTx)).isEqualTo(1);
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
    }

    @Test
    void blockedReversalLeavesTheTransactionPendingAndRoutesTheEventToTheDeadLetterTopic() {
        UUID source = createWalletId(uniqueCustomer());
        deposit(source, "100", UUID.randomUUID().toString());
        UUID target = createWalletId(uniqueCustomer());
        UUID third = createWalletId(uniqueCustomer());
        String transferTx = txId(transfer(source, target, "100", UUID.randomUUID().toString()));
        transfer(target, third, "70", UUID.randomUUID().toString());
        policy.reject(UUID.fromString(transferTx));
        double blockedBefore = counter("payments.settlement.reversal.blocked");

        sweeper.sweepOnce();

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(counter("payments.settlement.reversal.blocked")).isEqualTo(blockedBefore + 1));
        List<ConsumerRecord<String, String>> dead = TopicReader.awaitRecords(DLT, source.toString(), 1, Duration.ofSeconds(20))
                .stream().filter(r -> r.value().contains(transferTx)).toList();
        assertThat(dead).hasSize(1);
        assertThat(TopicReader.header(dead.get(0), "settlement-failure")).isEqualTo("REVERSAL_BLOCKED");
        assertThat(status(transferTx)).isEqualTo("PENDING");
        assertThat(reversalCount(transferTx)).isZero();
        assertThat(balanceOf(target)).isEqualByComparingTo("30");
    }

    @Test
    void rejectedDepositIsNotReversedAndGoesToTheDeadLetterTopic() {
        UUID wallet = createWalletId(uniqueCustomer());
        String depositTx = txId(deposit(wallet, "50", UUID.randomUUID().toString()));
        policy.reject(UUID.fromString(depositTx));

        sweeper.sweepOnce();

        List<ConsumerRecord<String, String>> dead = TopicReader.awaitRecords(DLT, wallet.toString(), 1, Duration.ofSeconds(30));
        assertThat(dead).hasSize(1);
        assertThat(status(depositTx)).isEqualTo("PENDING");
        assertThat(balanceOf(wallet)).isEqualByComparingTo("50");
    }

    @Test
    void duplicateDeliveriesOfARejectedEventProduceExactlyOneReversal() {
        UUID source = createWalletId(uniqueCustomer());
        deposit(source, "100", UUID.randomUUID().toString());
        UUID target = createWalletId(uniqueCustomer());
        String transferTx = txId(transfer(source, target, "40", UUID.randomUUID().toString()));
        policy.reject(UUID.fromString(transferTx));
        sweeper.sweepOnce();
        awaitStatus(transferTx, "FAILED");

        for (int i = 0; i < 3; i++) {
            redeliver(source.toString(), transferTx);
        }

        double alreadySettled = counter("payments.settlement.total", "outcome", "ALREADY_SETTLED");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(counter("payments.settlement.total", "outcome", "ALREADY_SETTLED")).isGreaterThanOrEqualTo(alreadySettled));
        assertThat(reversalCount(transferTx)).isEqualTo(1);
        assertThat(balanceOf(source)).isEqualByComparingTo("100");
    }

    @Test
    void consumerLogsCarryTheOriginalRequestTid() {
        Logger logger = (Logger) LoggerFactory.getLogger(SettlementConsumer.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            UUID wallet = createWalletId(uniqueCustomer());
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("Idempotency-Key", UUID.randomUUID().toString());
            headers.set("X-TID", "tid-settlement-7");
            String depositTx = txId(rest.exchange("/api/v1/wallets/" + wallet + "/deposits", HttpMethod.POST,
                    new HttpEntity<>("{\"amount\":10}", headers), JsonNode.class));

            sweeper.sweepOnce();
            awaitStatus(depositTx, "COMPLETED");

            await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(appender.list).anySatisfy(event ->
                            assertThat(event.getMDCPropertyMap()).containsEntry("TID", "tid-settlement-7")));
        } finally {
            logger.detachAppender(appender);
        }
    }
}
