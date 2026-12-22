package com.platform.core.domain;

import com.platform.core.domain.exception.InvalidRequestException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WalletProvisioningSettingsTest {

    @Test
    void acceptsZeroAndPositiveBonuses() {
        assertThat(new WalletProvisioningSettings(Money.ils(new BigDecimal("1000.0000"))).hasInitialCredit()).isTrue();
        assertThat(new WalletProvisioningSettings(Money.zero()).hasInitialCredit()).isFalse();
    }

    @Test
    void rejectsANegativeBonus() {
        assertThatThrownBy(() -> new WalletProvisioningSettings(Money.ils(new BigDecimal("-1"))))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void rejectsNull() {
        assertThatThrownBy(() -> new WalletProvisioningSettings(null)).isInstanceOf(NullPointerException.class);
    }
}
