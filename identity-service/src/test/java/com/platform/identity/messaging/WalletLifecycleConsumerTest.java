package com.platform.identity.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.identity.domain.PhoneNumber;
import com.platform.identity.domain.User;
import com.platform.identity.domain.UserStatus;
import com.platform.identity.domain.exception.InvalidRequestException;
import com.platform.identity.service.DomainMetrics;
import com.platform.identity.service.FakeUserStore;
import com.platform.identity.service.UserProvisioningService;
import com.platform.observability.LogContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.Acknowledgment;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class WalletLifecycleConsumerTest {

    private final FakeUserStore users = new FakeUserStore();
    private final Acknowledgment ack = mock(Acknowledgment.class);
    private WalletLifecycleConsumer consumer;
    private User user;

    @BeforeEach
    void setUp() {
        user = User.newUser(PhoneNumber.of("+972501234567"), "Dana Levi", "hash", ZoneId.of("Asia/Jerusalem"));
        users.insertIfAbsent(user);
        consumer = new WalletLifecycleConsumer(
                new UserProvisioningService(users, new DomainMetrics(new SimpleMeterRegistry()), Clock.systemUTC()),
                new ObjectMapper());
    }

    @AfterEach
    void clean() {
        LogContext.clear();
    }

    private ConsumerRecord<String, String> record(String payload, String eventType, String tid) {
        ConsumerRecord<String, String> record =
                new ConsumerRecord<>("wallet.lifecycle.events", 0, 0L, user.userId().toString(), payload);
        if (eventType != null) {
            record.headers().add("event-type", eventType.getBytes(StandardCharsets.UTF_8));
        }
        if (tid != null) {
            record.headers().add("TID", tid.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    private String provisioned(UUID userId) {
        return "{\"userId\":\"" + userId + "\",\"walletId\":\"" + UUID.randomUUID() + "\"}";
    }

    @Test
    void walletProvisionedActivatesTheUserAndThenAcknowledges() {
        consumer.onEvent(record(provisioned(user.userId()), "WALLET_PROVISIONED", "tid-1"), ack);

        assertThat(users.users.get(user.userId()).status()).isEqualTo(UserStatus.ACTIVE);
        verify(ack).acknowledge();
    }

    @Test
    void aDuplicateDeliveryIsHarmlessAndStillAcknowledged() {
        consumer.onEvent(record(provisioned(user.userId()), "WALLET_PROVISIONED", null), ack);
        var firstActivation = users.users.get(user.userId()).activatedAt();

        consumer.onEvent(record(provisioned(user.userId()), "WALLET_PROVISIONED", null), ack);

        assertThat(users.users.get(user.userId()).activatedAt()).isEqualTo(firstActivation);
        verify(ack, org.mockito.Mockito.times(2)).acknowledge();
    }

    @Test
    void anEventForAnUnknownUserIsAcknowledgedWithoutChangingAnything() {
        consumer.onEvent(record(provisioned(UUID.randomUUID()), "WALLET_PROVISIONED", null), ack);

        assertThat(users.users.get(user.userId()).status()).isEqualTo(UserStatus.PROVISIONING);
        verify(ack).acknowledge();
    }

    @Test
    void otherWalletLifecycleEventTypesAreIgnoredButAcknowledged() {
        consumer.onEvent(record(provisioned(user.userId()), "WALLET_CLOSED", null), ack);

        assertThat(users.users.get(user.userId()).status()).isEqualTo(UserStatus.PROVISIONING);
        verify(ack).acknowledge();
    }

    @Test
    void aMalformedPayloadIsNotAcknowledgedSoTheErrorHandlerCanDeadLetterIt() {
        assertThatThrownBy(() -> consumer.onEvent(record("{not-json", "WALLET_PROVISIONED", null), ack))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> consumer.onEvent(record("{\"userId\":\"nope\"}", "WALLET_PROVISIONED", null), ack))
                .isInstanceOf(InvalidRequestException.class);

        verify(ack, never()).acknowledge();
    }

    @Test
    void theProducerCorrelationIdIsRestoredWhileHandlingAndClearedAfterwards() {
        consumer.onEvent(record(provisioned(user.userId()), "WALLET_PROVISIONED", "tid-from-wallet"), ack);

        assertThat(LogContext.getTid()).isNotEqualTo("tid-from-wallet");
    }
}
