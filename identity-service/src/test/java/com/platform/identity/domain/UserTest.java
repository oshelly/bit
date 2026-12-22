package com.platform.identity.domain;

import com.platform.identity.domain.exception.InvalidRequestException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UserTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    private User newUser() {
        return User.newUser(PhoneNumber.of("+972501234567"), "Dana Levi", "hash", ZoneId.of("Asia/Jerusalem"));
    }

    @Test
    void aNewUserIsProvisioningWithoutAnActivationTime() {
        User user = newUser();

        assertThat(user.status()).isEqualTo(UserStatus.PROVISIONING);
        assertThat(user.activatedAt()).isNull();
        assertThat(user.createdAt()).isNotNull();
    }

    @Test
    void activationMovesToActiveAndRecordsTheTime() {
        User active = newUser().activate(NOW);

        assertThat(active.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(active.activatedAt()).isEqualTo(NOW);
    }

    @Test
    void toStringHidesTheHashAndMasksThePhone() {
        assertThat(newUser().toString()).doesNotContain("hash").doesNotContain("+972501234567").contains("+97250");
    }

    @Test
    void blankNameIsRejected() {
        assertThatThrownBy(() -> User.requireFullName("  ")).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void timeZoneDefaultsToJerusalemAndRejectsOffsets() {
        assertThat(User.parseTimeZone(null)).isEqualTo(ZoneId.of("Asia/Jerusalem"));
        assertThat(User.parseTimeZone("Europe/Paris")).isEqualTo(ZoneId.of("Europe/Paris"));
        assertThatThrownBy(() -> User.parseTimeZone("+02:00")).isInstanceOf(InvalidRequestException.class);
    }
}
