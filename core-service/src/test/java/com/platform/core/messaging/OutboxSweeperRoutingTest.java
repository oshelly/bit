package com.platform.core.messaging;

import com.platform.core.domain.ClaimedOutboxEvent;
import com.platform.core.domain.OutboxEvent;
import com.platform.core.domain.OutboxRetryPolicy;
import com.platform.core.domain.OutboxSettings;
import com.platform.core.service.OutboxService;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Fast unit test (no Docker): the sweeper publishes each outbox event type to its own topic. */
@SuppressWarnings("unchecked")
class OutboxSweeperRoutingTest {

    private static final String SETTLEMENT = "transactions.settlement";
    private static final String LIFECYCLE = "wallet.lifecycle.events";
    private static final String HISTORY = "transactions.lifecycle.events";

    private final OutboxService outbox = mock(OutboxService.class);
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final OutboxSettings settings = new OutboxSettings(10, Duration.ofSeconds(30), Duration.ofSeconds(1),
            new OutboxRetryPolicy(Duration.ofSeconds(1), Duration.ofMinutes(1), 3));
    private final OutboxSweeper sweeper = new OutboxSweeper(outbox, kafka, settings, true, SETTLEMENT, LIFECYCLE, HISTORY);

    private ProducerRecord<String, String> sweepOne(String eventType, UUID aggregateId) {
        UUID eventId = UUID.randomUUID();
        when(outbox.claimBatch()).thenReturn(List.of(new ClaimedOutboxEvent(eventId, aggregateId, null, eventType,
                "{\"k\":\"v\"}", "tid-1", 0)));
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));

        assertThat(sweeper.sweepOnce()).isEqualTo(1);

        ArgumentCaptor<ProducerRecord<String, String>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka).send(sent.capture());
        verify(outbox).markPublished(eventId);
        return sent.getValue();
    }

    @Test
    void walletProvisionedGoesToTheWalletLifecycleTopicKeyedByUserId() {
        UUID userId = UUID.randomUUID();

        ProducerRecord<String, String> record = sweepOne(OutboxEvent.WALLET_PROVISIONED, userId);

        assertThat(record.topic()).isEqualTo(LIFECYCLE);
        assertThat(record.key()).isEqualTo(userId.toString());
        assertThat(new String(record.headers().lastHeader("event-type").value(), StandardCharsets.UTF_8))
                .isEqualTo("WALLET_PROVISIONED");
    }

    @Test
    void ledgerEventsKeepGoingToTheSettlementTopic() {
        assertThat(sweepOne(OutboxEvent.DEPOSIT_CREATED, UUID.randomUUID()).topic()).isEqualTo(SETTLEMENT);
    }

    @Test
    void transferEventsGoToTheSettlementTopic() {
        assertThat(sweeper.topicFor(OutboxEvent.TRANSFER_CREATED)).isEqualTo(SETTLEMENT);
        assertThat(sweeper.topicFor(OutboxEvent.WALLET_PROVISIONED)).isEqualTo(LIFECYCLE);
    }

    @Test
    void historyProjectionEventsGoToTheTransactionLifecycleTopicKeyedByOwnerWallet() {
        UUID ownerWalletId = UUID.randomUUID();

        ProducerRecord<String, String> record = sweepOne(OutboxEvent.TRANSACTION_HISTORY_UPSERT, ownerWalletId);

        assertThat(record.topic()).isEqualTo(HISTORY);
        assertThat(record.key()).isEqualTo(ownerWalletId.toString());
    }
}
