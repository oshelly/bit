package com.platform.identity.messaging;

import com.platform.identity.domain.OutboxEvent;
import com.platform.identity.domain.OutboxRetryPolicy;
import com.platform.identity.domain.OutboxSettings;
import com.platform.identity.domain.OutboxStatus;
import com.platform.identity.service.DomainMetrics;
import com.platform.identity.service.FakeOutboxStore;
import com.platform.identity.service.OutboxService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class IdentityOutboxSweeperTest {

    private static final String TOPIC = "identity.users.events";

    private final FakeOutboxStore store = new FakeOutboxStore();
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private IdentityOutboxSweeper sweeper;
    private OutboxEvent event;

    @BeforeEach
    void setUp() {
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(i -> i.<TransactionCallback<Object>>getArgument(0).doInTransaction(null));
        OutboxSettings settings = new OutboxSettings(10, Duration.ofSeconds(30), Duration.ofSeconds(1),
                new OutboxRetryPolicy(Duration.ofSeconds(1), Duration.ofMinutes(5), 3));
        OutboxService outbox = new OutboxService(store, settings, tx, new DomainMetrics(registry));
        sweeper = new IdentityOutboxSweeper(outbox, kafka, settings, true, TOPIC);
        event = new OutboxEvent(UUID.randomUUID(), UUID.randomUUID(), OutboxEvent.USER_REGISTERED,
                "{\"userId\":\"x\"}", "tid-reg-1");
        store.append(event);
    }

    @Test
    void publishesToTheUsersTopicKeyedByUserIdWithEventHeadersAndMarksItPublished() {
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));

        int claimed = sweeper.sweepOnce();

        assertThat(claimed).isEqualTo(1);
        ArgumentCaptor<ProducerRecord<String, String>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka).send(sent.capture());
        ProducerRecord<String, String> record = sent.getValue();
        assertThat(record.topic()).isEqualTo(TOPIC);
        assertThat(record.key()).isEqualTo(event.aggregateId().toString());
        assertThat(record.value()).isEqualTo(event.payload());
        assertThat(new String(record.headers().lastHeader("event-id").value(), StandardCharsets.UTF_8))
                .isEqualTo(event.eventId().toString());
        assertThat(new String(record.headers().lastHeader("event-type").value(), StandardCharsets.UTF_8))
                .isEqualTo("USER_REGISTERED");
        assertThat(store.statuses.get(event.eventId())).isEqualTo(OutboxStatus.PUBLISHED);
        assertThat(registry.get("identity.outbox.published.total").tag("outcome", "SUCCESS").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void aPublishedEventIsNotPublishedAgain() {
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
        sweeper.sweepOnce();

        assertThat(sweeper.sweepOnce()).isZero();
        verify(kafka, org.mockito.Mockito.times(1)).send(any(ProducerRecord.class));
    }

    @Test
    void aKafkaFailureKeepsTheEventPendingWithRetryAccounting() {
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        sweeper.sweepOnce();

        assertThat(store.statuses.get(event.eventId())).isEqualTo(OutboxStatus.PENDING);
        assertThat(store.failures.get(event.eventId())).isEqualTo(1);
        assertThat(registry.get("identity.outbox.published.total").tag("outcome", "FAILURE").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void theEventTurnsDeadAfterTheLastAllowedRetry() {
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        sweeper.sweepOnce();
        sweeper.sweepOnce();
        sweeper.sweepOnce();

        assertThat(store.statuses.get(event.eventId())).isEqualTo(OutboxStatus.DEAD);
        assertThat(registry.get("identity.outbox.dead.total").counter().count()).isEqualTo(1.0);
        sweeper.sweepOnce();
        verify(kafka, org.mockito.Mockito.times(3)).send(any(ProducerRecord.class));
    }

    @Test
    void aDisabledSweeperDoesNothingOnTheSchedule() {
        OutboxService outbox = mock(OutboxService.class);
        new IdentityOutboxSweeper(outbox, kafka, new OutboxSettings(1, Duration.ofSeconds(1), Duration.ofSeconds(1),
                new OutboxRetryPolicy(Duration.ofSeconds(1), Duration.ofSeconds(2), 1)), false, TOPIC).scheduledSweep();

        verify(outbox, never()).claimBatch();
    }
}
