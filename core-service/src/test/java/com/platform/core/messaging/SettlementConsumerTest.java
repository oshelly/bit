package com.platform.core.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.service.SettlementOutcome;
import com.platform.core.service.SettlementService;
import com.platform.observability.LogContext;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class SettlementConsumerTest {

    private final SettlementService service = mock(SettlementService.class);
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final Acknowledgment ack = mock(Acknowledgment.class);
    private final SettlementConsumer consumer = new SettlementConsumer(service, kafka, new ObjectMapper());

    private final UUID txId = UUID.randomUUID();
    private final String key = UUID.randomUUID().toString();

    @AfterEach
    void clean() {
        LogContext.clear();
    }

    private ConsumerRecord<String, String> record(String tid) {
        ConsumerRecord<String, String> record = new ConsumerRecord<>("transactions.settlement", 0, 0L, key,
                "{\"transactionId\":\"" + txId + "\",\"amount\":\"5\"}");
        record.headers().add("event-id", UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add("event-type", "TRANSFER_CREATED".getBytes(StandardCharsets.UTF_8));
        if (tid != null) {
            record.headers().add("TID", tid.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    @Test
    void settlesTheTransactionNamedInThePayloadAndAcknowledgesAfterwards() {
        when(service.settle(txId)).thenReturn(SettlementOutcome.COMPLETED);

        consumer.onEvent(record("tid-1"), ack);

        InOrder order = inOrder(service, ack);
        order.verify(service).settle(txId);
        order.verify(ack).acknowledge();
        verify(kafka, never()).send(any(ProducerRecord.class));
    }

    @Test
    void restoresTheTidFromTheHeaderBeforeSettlingAndClearsItAfterwards() {
        AtomicReference<String> tidSeenByService = new AtomicReference<>();
        when(service.settle(txId)).thenAnswer(invocation -> {
            tidSeenByService.set(LogContext.getTid());
            return SettlementOutcome.COMPLETED;
        });

        consumer.onEvent(record("tid-from-header"), ack);

        assertThat(tidSeenByService.get()).isEqualTo("tid-from-header");
        assertThat(LogContext.getTid()).isNull();
    }

    @Test
    void blockedReversalGoesToTheDeadLetterTopicBeforeTheAcknowledgement() {
        when(service.settle(txId)).thenReturn(SettlementOutcome.REVERSAL_BLOCKED);
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));

        consumer.onEvent(record("tid-2"), ack);

        ArgumentCaptor<ProducerRecord<String, String>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        InOrder order = inOrder(kafka, ack);
        order.verify(kafka).send(sent.capture());
        order.verify(ack).acknowledge();
        assertThat(sent.getValue().topic()).isEqualTo("transactions.settlement.dlt");
        assertThat(sent.getValue().key()).isEqualTo(key);
        assertThat(sent.getValue().value()).contains(txId.toString());
        assertThat(new String(sent.getValue().headers().lastHeader("settlement-failure").value(), StandardCharsets.UTF_8))
                .isEqualTo("REVERSAL_BLOCKED");
        assertThat(sent.getValue().headers().lastHeader("event-type")).isNotNull();
    }

    @Test
    void doesNotAcknowledgeWhenTheDeadLetterPublishFails() {
        when(service.settle(txId)).thenReturn(SettlementOutcome.REVERSAL_BLOCKED);
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("down")));

        assertThatThrownBy(() -> consumer.onEvent(record("tid-3"), ack)).isInstanceOf(RuntimeException.class);

        verify(ack, never()).acknowledge();
    }

    @Test
    void doesNotAcknowledgeWhenSettlementFailsSoTheErrorHandlerCanRetry() {
        when(service.settle(txId)).thenThrow(new ResourceNotFoundException());

        assertThatThrownBy(() -> consumer.onEvent(record("tid-4"), ack)).isInstanceOf(ResourceNotFoundException.class);

        verify(ack, never()).acknowledge();
    }

    @Test
    void malformedPayloadIsRejectedWithoutAcknowledgement() {
        ConsumerRecord<String, String> bad = new ConsumerRecord<>("transactions.settlement", 0, 0L, key, "{not-json");

        assertThatThrownBy(() -> consumer.onEvent(bad, ack)).isInstanceOf(RuntimeException.class);

        verify(ack, never()).acknowledge();
    }
}
