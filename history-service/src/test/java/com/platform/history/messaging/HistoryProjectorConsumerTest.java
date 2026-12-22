package com.platform.history.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.history.domain.HistoryEntry;
import com.platform.history.domain.TransactionDirection;
import com.platform.history.domain.TransactionStatus;
import com.platform.history.domain.TransactionType;
import com.platform.history.domain.exception.InvalidRequestException;
import com.platform.history.service.HistoryProjectionService;
import com.platform.history.service.ProjectionOutcome;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.kafka.support.Acknowledgment;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Fast unit test (no Docker): payload parsing, manual acknowledgment and error propagation of the projector. */
class HistoryProjectorConsumerTest {

    private final HistoryProjectionService projection = mock(HistoryProjectionService.class);
    private final Acknowledgment ack = mock(Acknowledgment.class);
    private final HistoryProjectorConsumer consumer = new HistoryProjectorConsumer(projection, new ObjectMapper());

    private final UUID ownerUser = UUID.randomUUID();
    private final UUID ownerWallet = UUID.randomUUID();
    private final UUID transactionId = UUID.randomUUID();
    private final UUID counterpartyUser = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        when(projection.project(any())).thenReturn(ProjectionOutcome.APPLIED);
    }

    private String transferPayload(String status, String failureReason) {
        return "{\"ownerUserId\":\"" + ownerUser + "\",\"ownerWalletId\":\"" + ownerWallet + "\",\"transactionId\":\""
                + transactionId + "\",\"occurredAt\":\"2026-12-21T14:30:00Z\",\"amount\":\"25.5000\",\"currency\":\"ILS\","
                + "\"transactionType\":\"TRANSFER\",\"direction\":\"OUTGOING\",\"status\":\"" + status + "\","
                + "\"counterpartyUserId\":\"" + counterpartyUser + "\",\"counterpartyPhone\":\"+972521234567\","
                + "\"counterpartyFullName\":\"Noam \\\"N\\\" Cohen\","
                + "\"failureReason\":" + (failureReason == null ? "null" : "\"" + failureReason + "\"")
                + ",\"reversesTransactionId\":null}";
    }

    private ConsumerRecord<String, String> record(String payload, String eventType) {
        ConsumerRecord<String, String> record = new ConsumerRecord<>("transactions.lifecycle.events", 2, 7L,
                ownerWallet.toString(), payload);
        if (eventType != null) {
            record.headers().add("event-type", eventType.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    @Test
    void upsertsTheParsedEventAndAcknowledgesAfterwards() {
        consumer.onEvent(record(transferPayload("PENDING", null), "TRANSACTION_HISTORY_UPSERT"), ack);

        ArgumentCaptor<HistoryEntry> entry = ArgumentCaptor.forClass(HistoryEntry.class);
        InOrder order = inOrder(projection, ack);
        order.verify(projection).project(entry.capture());
        order.verify(ack).acknowledge();
        HistoryEntry parsed = entry.getValue();
        assertThat(parsed.ownerUserId()).isEqualTo(ownerUser);
        assertThat(parsed.ownerWalletId()).isEqualTo(ownerWallet);
        assertThat(parsed.transactionId()).isEqualTo(transactionId);
        assertThat(parsed.occurredAt()).isEqualTo(Instant.parse("2026-12-21T14:30:00Z"));
        assertThat(parsed.amount()).isEqualByComparingTo(new BigDecimal("25.5"));
        assertThat(parsed.transactionType()).isEqualTo(TransactionType.TRANSFER);
        assertThat(parsed.direction()).isEqualTo(TransactionDirection.OUTGOING);
        assertThat(parsed.status()).isEqualTo(TransactionStatus.PENDING);
        assertThat(parsed.counterpartyUserId()).isEqualTo(counterpartyUser);
        assertThat(parsed.counterpartyPhone()).isEqualTo("+972521234567");
        assertThat(parsed.counterpartyFullName()).isEqualTo("Noam \"N\" Cohen");
        assertThat(parsed.failureReason()).isNull();
        assertThat(parsed.reversesTransactionId()).isNull();
    }

    @Test
    void carriesTheFailureReasonOfAFailedTransfer() {
        consumer.onEvent(record(transferPayload("FAILED", "SETTLEMENT_REJECTED"), "TRANSACTION_HISTORY_UPSERT"), ack);

        ArgumentCaptor<HistoryEntry> entry = ArgumentCaptor.forClass(HistoryEntry.class);
        verify(projection).project(entry.capture());
        assertThat(entry.getValue().status()).isEqualTo(TransactionStatus.FAILED);
        assertThat(entry.getValue().failureReason()).isEqualTo("SETTLEMENT_REJECTED");
    }

    @Test
    void aSystemCreditHasNullCounterpartyFields() {
        String payload = "{\"ownerUserId\":\"" + ownerUser + "\",\"ownerWalletId\":\"" + ownerWallet
                + "\",\"transactionId\":\"" + transactionId + "\",\"occurredAt\":\"2026-12-21T14:30:00Z\",\"amount\":\"1000.0000\","
                + "\"currency\":\"ILS\",\"transactionType\":\"DEPOSIT\",\"direction\":\"SYSTEM_CREDIT\","
                + "\"status\":\"PENDING\",\"counterpartyUserId\":null,\"counterpartyPhone\":null,"
                + "\"counterpartyFullName\":null,\"failureReason\":null,\"reversesTransactionId\":null}";

        consumer.onEvent(record(payload, null), ack);

        ArgumentCaptor<HistoryEntry> entry = ArgumentCaptor.forClass(HistoryEntry.class);
        verify(projection).project(entry.capture());
        assertThat(entry.getValue().direction()).isEqualTo(TransactionDirection.SYSTEM_CREDIT);
        assertThat(entry.getValue().counterpartyUserId()).isNull();
        verify(ack).acknowledge();
    }

    @Test
    void aRedeliveredEventIsAppliedIdempotentlyAndAcknowledgedBothTimes() {
        when(projection.project(any())).thenReturn(ProjectionOutcome.APPLIED, ProjectionOutcome.IGNORED);
        ConsumerRecord<String, String> record = record(transferPayload("COMPLETED", null), "TRANSACTION_HISTORY_UPSERT");

        consumer.onEvent(record, ack);
        consumer.onEvent(record, ack);

        verify(projection, times(2)).project(any());
        verify(ack, times(2)).acknowledge();
    }

    @Test
    void anIgnoredStaleEventIsStillAcknowledged() {
        when(projection.project(any())).thenReturn(ProjectionOutcome.IGNORED);

        consumer.onEvent(record(transferPayload("PENDING", null), "TRANSACTION_HISTORY_UPSERT"), ack);

        verify(ack).acknowledge();
    }

    @Test
    void anUnreadablePayloadIsRejectedWithoutAcknowledgingOrProjecting() {
        assertThatThrownBy(() -> consumer.onEvent(record("not json", "TRANSACTION_HISTORY_UPSERT"), ack))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> consumer.onEvent(record("{\"ownerUserId\":\"nope\"}", null), ack))
                .isInstanceOf(InvalidRequestException.class);

        verify(projection, never()).project(any());
        verify(ack, never()).acknowledge();
    }

    @Test
    void aDatabaseFailureLeavesTheOffsetUnacknowledgedForRetryAndDeadLettering() {
        when(projection.project(any())).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> consumer.onEvent(record(transferPayload("PENDING", null), null), ack))
                .isInstanceOf(IllegalStateException.class);

        verify(ack, never()).acknowledge();
    }

    @Test
    void anUnrelatedEventTypeIsSkippedAndAcknowledged() {
        consumer.onEvent(record(transferPayload("PENDING", null), "SOMETHING_ELSE"), ack);

        verify(projection, never()).project(any());
        verify(ack).acknowledge();
    }
}
