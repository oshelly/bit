package com.platform.core.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.core.domain.UserRegisteredEvent;
import com.platform.core.domain.exception.InvalidRequestException;
import com.platform.core.service.ProvisioningOutcome;
import com.platform.core.service.WalletProvisioningService;
import com.platform.observability.LogContext;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.support.Acknowledgment;

import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Fast unit test (no Docker, no broker) of the identity.users.events consumer. */
class UserEventsConsumerTest {

    private final WalletProvisioningService provisioning = mock(WalletProvisioningService.class);
    private final Acknowledgment ack = mock(Acknowledgment.class);
    private final UserEventsConsumer consumer = new UserEventsConsumer(provisioning, new ObjectMapper());

    private final UUID userId = UUID.randomUUID();

    @AfterEach
    void clean() {
        LogContext.clear();
    }

    private ConsumerRecord<String, String> record(String payload, String eventType) {
        ConsumerRecord<String, String> record = new ConsumerRecord<>("identity.users.events", 0, 0L,
                userId.toString(), payload);
        record.headers().add("event-id", UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        if (eventType != null) {
            record.headers().add("event-type", eventType.getBytes(StandardCharsets.UTF_8));
        }
        record.headers().add("TID", "tid-1".getBytes(StandardCharsets.UTF_8));
        return record;
    }

    private String payload() {
        return "{\"userId\":\"" + userId + "\",\"phoneNumber\":\"+972501234567\",\"fullName\":\"Dana Levi\","
                + "\"timeZone\":\"Asia/Jerusalem\"}";
    }

    @Test
    void provisionsTheWalletOfTheRegisteredUserAndAcknowledgesAfterwards() {
        when(provisioning.provision(any())).thenReturn(ProvisioningOutcome.PROVISIONED);

        consumer.onEvent(record(payload(), "USER_REGISTERED"), ack);

        ArgumentCaptor<UserRegisteredEvent> event = ArgumentCaptor.forClass(UserRegisteredEvent.class);
        var order = org.mockito.Mockito.inOrder(provisioning, ack);
        order.verify(provisioning).provision(event.capture());
        order.verify(ack).acknowledge();
        assertThat(event.getValue().userId()).isEqualTo(userId);
        assertThat(event.getValue().phoneNumber().value()).isEqualTo("+972501234567");
        assertThat(event.getValue().fullName()).isEqualTo("Dana Levi");
        assertThat(event.getValue().timeZone()).isEqualTo(ZoneId.of("Asia/Jerusalem"));
    }

    @Test
    void aRedeliveredEventIsAcknowledgedAsAnIdempotentNoOp() {
        when(provisioning.provision(any())).thenReturn(ProvisioningOutcome.ALREADY_PROVISIONED);

        consumer.onEvent(record(payload(), "USER_REGISTERED"), ack);

        verify(ack).acknowledge();
    }

    @Test
    void aRecordWithoutAnEventTypeHeaderIsStillProcessed() {
        when(provisioning.provision(any())).thenReturn(ProvisioningOutcome.PROVISIONED);

        consumer.onEvent(record(payload(), null), ack);

        verify(provisioning).provision(any());
        verify(ack).acknowledge();
    }

    @Test
    void otherEventTypesAreIgnoredAndAcknowledged() {
        consumer.onEvent(record(payload(), "USER_DEACTIVATED"), ack);

        verify(provisioning, never()).provision(any());
        verify(ack).acknowledge();
    }

    @Test
    void anUnreadablePayloadIsNotAcknowledgedSoTheErrorHandlerRoutesItToTheDeadLetterTopic() {
        assertThatThrownBy(() -> consumer.onEvent(record("{not json", "USER_REGISTERED"), ack))
                .isInstanceOf(InvalidRequestException.class);

        verify(provisioning, never()).provision(any());
        verify(ack, never()).acknowledge();
    }

    @Test
    void anInvalidPhoneNumberIsNotAcknowledgedAndNeverReachesTheService() {
        String bad = "{\"userId\":\"" + userId + "\",\"phoneNumber\":\"12\",\"fullName\":\"Dana\",\"timeZone\":\"UTC\"}";

        assertThatThrownBy(() -> consumer.onEvent(record(bad, "USER_REGISTERED"), ack))
                .isInstanceOf(InvalidRequestException.class);

        verify(provisioning, never()).provision(any());
        verify(ack, never()).acknowledge();
    }

    @Test
    void aProvisioningFailureIsNotAcknowledgedSoTheRecordIsRetried() {
        when(provisioning.provision(any())).thenThrow(new IllegalStateException("database unavailable"));

        assertThatThrownBy(() -> consumer.onEvent(record(payload(), "USER_REGISTERED"), ack))
                .isInstanceOf(IllegalStateException.class);

        verify(ack, never()).acknowledge();
    }

    @Test
    void theProducersCorrelationIdIsClearedAfterTheRecord() {
        when(provisioning.provision(any())).thenReturn(ProvisioningOutcome.PROVISIONED);

        consumer.onEvent(record(payload(), "USER_REGISTERED"), ack);

        assertThat(LogContext.getTid()).isNull();
    }
}
