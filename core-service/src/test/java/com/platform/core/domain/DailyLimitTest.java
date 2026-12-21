package com.platform.core.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DailyLimitTest {

    private static final UUID WALLET = UUID.fromString("11111111-2222-3333-4444-555555555555");

    private static String keyAt(String instant) {
        return keyAt(DailyLimit.DEFAULT_ZONE, instant);
    }

    private static String keyAt(ZoneId zone, String instant) {
        return DailyLimit.keyFor(WALLET, zone, Instant.parse(instant));
    }

    @Test
    void defaultZoneIsAsiaJerusalem() {
        assertThat(DailyLimit.DEFAULT_ZONE).isEqualTo(ZoneId.of("Asia/Jerusalem"));
    }

    @Test
    void sameInstantFallsOnDifferentLocalDaysForDifferentZones() {
        String instant = "2026-01-10T22:30:00Z";

        assertThat(keyAt(ZoneId.of("Asia/Jerusalem"), instant)).endsWith(":20260111"); // 00:30 local
        assertThat(keyAt(ZoneId.of("America/New_York"), instant)).endsWith(":20260110"); // 17:30 local
        assertThat(keyAt(ZoneId.of("Asia/Tokyo"), instant)).endsWith(":20260111"); // 07:30 local
        assertThat(keyAt(ZoneId.of("Pacific/Kiritimati"), instant)).endsWith(":20260111"); // UTC+14
        assertThat(keyAt(ZoneId.of("Pacific/Pago_Pago"), instant)).endsWith(":20260110"); // UTC-11
    }

    @Test
    void dayRollsOverAtLocalMidnightInNewYork() {
        // Winter UTC-5: local midnight of Jan 11 is 05:00Z.
        assertThat(keyAt(ZoneId.of("America/New_York"), "2026-01-11T04:59:59Z")).endsWith(":20260110");
        assertThat(keyAt(ZoneId.of("America/New_York"), "2026-01-11T05:00:00Z")).endsWith(":20260111");
    }

    @Test
    void dayRollsOverAtLocalMidnightInTokyo() {
        // UTC+9, no DST: local midnight of Jan 11 is 15:00Z on Jan 10.
        assertThat(keyAt(ZoneId.of("Asia/Tokyo"), "2026-01-10T14:59:59Z")).endsWith(":20260110");
        assertThat(keyAt(ZoneId.of("Asia/Tokyo"), "2026-01-10T15:00:00Z")).endsWith(":20260111");
    }

    @Test
    void newYorkDayBoundaryFollowsItsOwnDstSwitchOnMarch8th2026() {
        // Before the switch (UTC-5): midnight of Mar 8 is 05:00Z. After it (UTC-4): midnight of Mar 9 is 04:00Z.
        assertThat(keyAt(ZoneId.of("America/New_York"), "2026-03-08T04:59:59Z")).endsWith(":20260307");
        assertThat(keyAt(ZoneId.of("America/New_York"), "2026-03-08T05:00:00Z")).endsWith(":20260308");
        assertThat(keyAt(ZoneId.of("America/New_York"), "2026-03-09T03:59:59Z")).endsWith(":20260308");
        assertThat(keyAt(ZoneId.of("America/New_York"), "2026-03-09T04:00:00Z")).endsWith(":20260309");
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
        assertThat(DailyLimit.keyFor(UUID.randomUUID(), DailyLimit.DEFAULT_ZONE, Instant.parse("2026-01-10T12:00:00Z")))
                .isNotEqualTo(keyAt("2026-01-10T12:00:00Z"));
    }
}
