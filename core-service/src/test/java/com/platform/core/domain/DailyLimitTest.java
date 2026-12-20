package com.platform.core.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DailyLimitTest {

    private static final UUID WALLET = UUID.fromString("11111111-2222-3333-4444-555555555555");

    private static String keyAt(String instant) {
        return DailyLimit.keyFor(WALLET, Instant.parse(instant));
    }

    @Test
    void limitIsFiveThousandIlsInTenThousandthUnits() {
        assertThat(DailyLimit.LIMIT).isEqualTo(Money.ils("5000"));
        assertThat(DailyLimit.limitUnits()).isEqualTo(50_000_000L);
        assertThat(DailyLimit.toUnits(Money.ils("0.0001"))).isEqualTo(1L);
        assertThat(DailyLimit.toUnits(Money.ils("1234.5678"))).isEqualTo(12_345_678L);
        assertThat(DailyLimit.TTL_SECONDS).isEqualTo(25L * 3600L);
    }

    @Test
    void keyContainsWalletAndJerusalemLocalDate() {
        assertThat(keyAt("2026-01-10T12:00:00Z")).isEqualTo("limit:" + WALLET + ":20260110");
    }

    @Test
    void dayRollsOverAtLocalMidnightInWinterTime() {
        // UTC+2: local midnight of Jan 11 is 22:00Z on Jan 10.
        assertThat(keyAt("2026-01-10T21:59:59Z")).endsWith(":20260110");
        assertThat(keyAt("2026-01-10T22:00:00Z")).endsWith(":20260111");
    }

    @Test
    void dayRollsOverAtLocalMidnightInSummerTime() {
        // UTC+3: local midnight of Jun 11 is 21:00Z on Jun 10.
        assertThat(keyAt("2026-06-10T20:59:59Z")).endsWith(":20260610");
        assertThat(keyAt("2026-06-10T21:00:00Z")).endsWith(":20260611");
    }

    @Test
    void dayBoundaryFollowsTheDstSwitchOnMarch27th2026() {
        // Before the switch (UTC+2): midnight of Mar 27 is 22:00Z on Mar 26.
        assertThat(keyAt("2026-03-26T21:59:59Z")).endsWith(":20260326");
        assertThat(keyAt("2026-03-26T22:00:00Z")).endsWith(":20260327");
        // After the switch (UTC+3): the 23-hour day ends at 21:00Z on Mar 27.
        assertThat(keyAt("2026-03-27T20:59:59Z")).endsWith(":20260327");
        assertThat(keyAt("2026-03-27T21:00:00Z")).endsWith(":20260328");
    }

    @Test
    void differentWalletsHaveDifferentKeys() {
        assertThat(DailyLimit.keyFor(UUID.randomUUID(), Instant.parse("2026-01-10T12:00:00Z")))
                .isNotEqualTo(keyAt("2026-01-10T12:00:00Z"));
    }
}
