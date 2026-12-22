package com.platform.core.domain;

import com.platform.core.domain.exception.InvalidRequestException;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UserRegisteredEventTest {

    private static final UUID USER = UUID.randomUUID();

    @Test
    void buildsAValidatedEventFromTheRawPayloadFields() {
        UserRegisteredEvent event = UserRegisteredEvent.of(USER, "050-123 4567", "  Dana Levi ", "Asia/Jerusalem");

        assertThat(event.phoneNumber().value()).isEqualTo("+972501234567");
        assertThat(event.fullName()).isEqualTo("Dana Levi");
        assertThat(event.timeZone()).isEqualTo(ZoneId.of("Asia/Jerusalem"));
    }

    @Test
    void aMissingTimeZoneFallsBackToTheDefaultZone() {
        assertThat(UserRegisteredEvent.of(USER, "+972501234567", "Dana", null).timeZone()).isEqualTo(Wallet.DEFAULT_ZONE);
    }

    @Test
    void invalidFieldsAreRejectedWithoutEchoingTheRawPhone() {
        assertThatThrownBy(() -> UserRegisteredEvent.of(null, "+972501234567", "Dana", "UTC"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> UserRegisteredEvent.of(USER, "not-a-phone", "Dana", "UTC"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> UserRegisteredEvent.of(USER, "+972501234567", "   ", "UTC"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> UserRegisteredEvent.of(USER, "+972501234567", "x".repeat(121), "UTC"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> UserRegisteredEvent.of(USER, "+972501234567", "Dana", "Mars/Base"))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void toStringMasksThePhoneNumber() {
        assertThat(UserRegisteredEvent.of(USER, "+972501234567", "Dana", "UTC").toString()).doesNotContain("+972501234567");
    }
}
