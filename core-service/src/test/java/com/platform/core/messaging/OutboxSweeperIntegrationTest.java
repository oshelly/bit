package com.platform.core.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.core.OutboxFixture;
import com.platform.core.api.AbstractTransferIntegrationTest;
import com.platform.core.domain.exception.ConflictException;
import com.platform.core.service.OutboxService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.KafkaException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

class OutboxSweeperIntegrationTest extends AbstractTransferIntegrationTest {

    private static final String TOPIC = "transactions.settlement";

    @Autowired
    private OutboxSweeper sweeper;

    @MockitoSpyBean
    @SuppressWarnings("rawtypes") // Spring Boot defines KafkaTemplate<?, ?>; a generic spy field cannot be resolved
    private KafkaTemplate kafkaTemplate;

    @MockitoSpyBean
    private OutboxService outboxService;

    @Autowired
    private MeterRegistry meterRegistry;

    @BeforeEach
    void isolate() {
        OutboxFixture.neutralizeExistingPendingEvents(jdbc);
    }

    private String eventStatus(String transactionId) {
        return jdbc.queryForObject("SELECT status FROM wallet.outbox_events WHERE event_type <> 'TRANSACTION_HISTORY_UPSERT' AND transaction_id = ?::uuid", String.class, transactionId);
    }

    private double counter(String name, String... tags) {
        Counter counter = meterRegistry.find(name).tags(tags).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void outboxRowStoresTheRequestTidAtWriteTime() {
        UUID wallet = createWalletId(uniqueCustomer());

        String txId = depositWithTid(wallet, "tid-stored-1").getBody().path("transactionId").asText();

        assertThat(jdbc.queryForObject("SELECT tid FROM wallet.outbox_events WHERE event_type <> 'TRANSACTION_HISTORY_UPSERT' AND transaction_id = ?::uuid", String.class, txId))
                .isEqualTo("tid-stored-1");
    }

    @Test
    void sweepPublishesTheEventWithWalletKeyHeadersAndTheOriginalTid() {
        UUID wallet = createWalletId(uniqueCustomer());
        String txId = depositWithTid(wallet, "tid-publish-1").getBody().path("transactionId").asText();
        OutboxFixture.neutralizeHistoryEvents(jdbc);

        int processed = sweeper.sweepOnce();

        assertThat(processed).isEqualTo(1);
        List<ConsumerRecord<String, String>> records =
                TopicReader.awaitRecords(TOPIC, wallet.toString(), 1, Duration.ofSeconds(15));
        assertThat(records).hasSize(1);
        ConsumerRecord<String, String> record = records.get(0);
        assertThat(record.key()).isEqualTo(wallet.toString());
        assertThat(record.value()).contains(txId);
        assertThat(TopicReader.header(record, "event-type")).isEqualTo("DEPOSIT_CREATED");
        assertThat(TopicReader.header(record, "event-id")).isEqualTo(jdbc.queryForObject(
                "SELECT event_id::text FROM wallet.outbox_events WHERE event_type <> 'TRANSACTION_HISTORY_UPSERT' AND transaction_id = ?::uuid", String.class, txId));
        assertThat(TopicReader.header(record, "TID")).isEqualTo("tid-publish-1");
        assertThat(eventStatus(txId)).isEqualTo("PUBLISHED");
        assertThat(jdbc.queryForObject("SELECT published_at IS NOT NULL FROM wallet.outbox_events WHERE event_type <> 'TRANSACTION_HISTORY_UPSERT' AND transaction_id = ?::uuid",
                Boolean.class, txId)).isTrue();
    }

    @Test
    void publishedEventsAreNotPublishedAgain() {
        UUID wallet = createWalletId(uniqueCustomer());
        deposit(wallet, "10", UUID.randomUUID().toString());
        OutboxFixture.neutralizeHistoryEvents(jdbc);
        assertThat(sweeper.sweepOnce()).isEqualTo(1);

        assertThat(sweeper.sweepOnce()).isZero();
        assertThat(TopicReader.awaitRecords(TOPIC, wallet.toString(), 1, Duration.ofSeconds(10))).hasSize(1);
    }

    @Test
    void publishesTransferEventsKeyedBySourceWallet() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        String txId = transfer(source, target, "25", UUID.randomUUID().toString()).getBody().path("transactionId").asText();

        sweeper.sweepOnce();

        List<ConsumerRecord<String, String>> records =
                TopicReader.awaitRecords(TOPIC, source.toString(), 2, Duration.ofSeconds(15));
        assertThat(records).extracting(r -> TopicReader.header(r, "event-type"))
                .containsExactlyInAnyOrder("DEPOSIT_CREATED", "TRANSFER_CREATED");
        assertThat(eventStatus(txId)).isEqualTo("PUBLISHED");
    }

    @Test
    void kafkaOutageDoesNotAffectTransfersAndLeavesEventsPendingWithBackoff() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        OutboxFixture.neutralizeExistingPendingEvents(jdbc);
        doReturn(CompletableFuture.failedFuture(new KafkaException("broker down")))
                .when(kafkaTemplate).send(any(ProducerRecord.class));
        double failures = counter("payments.outbox.published.total", "outcome", "FAILURE");

        ResponseEntity<JsonNode> response = transfer(source, target, "25", UUID.randomUUID().toString());
        String txId = response.getBody().path("transactionId").asText();
        OutboxFixture.neutralizeHistoryEvents(jdbc);
        sweeper.sweepOnce();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(balanceOf(source)).isEqualByComparingTo("75");
        assertThat(eventStatus(txId)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT retry_count FROM wallet.outbox_events WHERE event_type <> 'TRANSACTION_HISTORY_UPSERT' AND transaction_id = ?::uuid",
                Integer.class, txId)).isEqualTo(1);
        assertThat(counter("payments.outbox.published.total", "outcome", "FAILURE")).isEqualTo(failures + 1);

        // Recovery: Kafka is back and the backoff has expired.
        Mockito.doCallRealMethod().when(kafkaTemplate).send(any(ProducerRecord.class));
        jdbc.update("UPDATE wallet.outbox_events SET locked_until = NOW() - INTERVAL '1 second' WHERE transaction_id = ?::uuid", txId);
        sweeper.sweepOnce();

        assertThat(eventStatus(txId)).isEqualTo("PUBLISHED");
        // The funding deposit event was neutralized above, so the topic holds exactly the transfer event.
        List<ConsumerRecord<String, String>> published =
                TopicReader.awaitRecords(TOPIC, source.toString(), 1, Duration.ofSeconds(15));
        assertThat(published).hasSize(1);
        assertThat(TopicReader.header(published.get(0), "event-type")).isEqualTo("TRANSFER_CREATED");
    }

    @Test
    void eventBecomesDeadAfterTenFailedAttemptsAndIsNotSweptAgain() {
        UUID wallet = createWalletId(uniqueCustomer());
        OutboxFixture.neutralizeExistingPendingEvents(jdbc);
        String txId = deposit(wallet, "10", UUID.randomUUID().toString()).getBody().path("transactionId").asText();
        OutboxFixture.neutralizeHistoryEvents(jdbc);
        doReturn(CompletableFuture.failedFuture(new KafkaException("broker down")))
                .when(kafkaTemplate).send(any(ProducerRecord.class));
        double dead = counter("payments.outbox.dead.total");

        for (int attempt = 1; attempt <= 10; attempt++) {
            jdbc.update("UPDATE wallet.outbox_events SET locked_until = NOW() - INTERVAL '1 second' "
                    + "WHERE transaction_id = ?::uuid AND status = 'PENDING'", txId);
            assertThat(sweeper.sweepOnce()).as("attempt %d", attempt).isEqualTo(1);
        }

        assertThat(eventStatus(txId)).isEqualTo("DEAD");
        assertThat(jdbc.queryForObject("SELECT retry_count FROM wallet.outbox_events WHERE event_type <> 'TRANSACTION_HISTORY_UPSERT' AND transaction_id = ?::uuid",
                Integer.class, txId)).isEqualTo(10);
        assertThat(counter("payments.outbox.dead.total")).isEqualTo(dead + 1);
        assertThat(sweeper.sweepOnce()).isZero();
    }

    @Test
    void crashAfterPublishingCausesAtLeastOnceRedeliveryWithTheSameEventId() {
        UUID wallet = createWalletId(uniqueCustomer());
        OutboxFixture.neutralizeExistingPendingEvents(jdbc);
        String txId = deposit(wallet, "10", UUID.randomUUID().toString()).getBody().path("transactionId").asText();
        OutboxFixture.neutralizeHistoryEvents(jdbc);
        // The first acknowledgement write fails: the record is on the topic but the row is not marked published.
        doThrow(new ConflictException()).doCallRealMethod().when(outboxService).markPublished(any());

        sweeper.sweepOnce();
        assertThat(eventStatus(txId)).isEqualTo("PENDING");
        jdbc.update("UPDATE wallet.outbox_events SET locked_until = NOW() - INTERVAL '1 second' WHERE transaction_id = ?::uuid", txId);
        sweeper.sweepOnce();

        assertThat(eventStatus(txId)).isEqualTo("PUBLISHED");
        List<ConsumerRecord<String, String>> records =
                TopicReader.awaitRecords(TOPIC, wallet.toString(), 2, Duration.ofSeconds(15));
        assertThat(records).hasSize(2);
        assertThat(TopicReader.header(records.get(0), "event-id")).isEqualTo(TopicReader.header(records.get(1), "event-id"));
    }

    @Test
    void sweepExposesThePendingGauge() {
        UUID wallet = createWalletId(uniqueCustomer());
        OutboxFixture.neutralizeExistingPendingEvents(jdbc);
        deposit(wallet, "10", UUID.randomUUID().toString());
        OutboxFixture.neutralizeHistoryEvents(jdbc);

        sweeper.sweepOnce();

        assertThat(meterRegistry.find("payments.outbox.pending").gauge()).isNotNull();
    }

    @Test
    void historyEventsOfADepositAreRelayedToTheLifecycleTopicKeyedByTheOwnerWallet() {
        UUID wallet = createWalletId(uniqueCustomer());
        OutboxFixture.neutralizeExistingPendingEvents(jdbc);
        String txId = deposit(wallet, "10", UUID.randomUUID().toString()).getBody().path("transactionId").asText();

        sweeper.sweepOnce();

        List<ConsumerRecord<String, String>> records = TopicReader.awaitRecords("transactions.lifecycle.events",
                wallet.toString(), 1, Duration.ofSeconds(15));
        assertThat(records).hasSize(1);
        assertThat(TopicReader.header(records.get(0), "event-type")).isEqualTo("TRANSACTION_HISTORY_UPSERT");
        assertThat(records.get(0).value()).contains(txId).contains("\"direction\": \"SYSTEM_CREDIT\"")
                .contains("\"status\": \"PENDING\"");
    }
}
