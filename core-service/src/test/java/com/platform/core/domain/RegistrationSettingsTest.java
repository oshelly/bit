package com.platform.core.domain;

import com.platform.core.domain.exception.InvalidRequestException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RegistrationSettingsTest {

    @Test
    void acceptsZeroAndPositiveBonuses() {
        assertThat(new RegistrationSettings(Money.ils(new BigDecimal("1000.0000"))).hasInitialCredit()).isTrue();
        assertThat(new RegistrationSettings(Money.zero()).hasInitialCredit()).isFalse();
    }

    @Test
    void rejectsANegativeBonus() {
        assertThatThrownBy(() -> new RegistrationSettings(Money.ils(new BigDecimal("-1"))))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void rejectsNull() {
        assertThatThrownBy(() -> new RegistrationSettings(null)).isInstanceOf(NullPointerException.class);
    }
}
