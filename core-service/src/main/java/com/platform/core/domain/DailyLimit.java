package com.platform.core.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * Daily outgoing P2P limit: 5,000.0000 ILS per wallet per calendar day of the wallet's own time zone
 * ({@code wallets.time_zone}, default Asia/Jerusalem).
 */
public final class DailyLimit {

    public static final Money LIMIT = Money.ils("5000");
    public static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Jerusalem");
    /** 25 hours: the longest possible local day (a DST fall-back day) in any zone. */
    public static final long TTL_SECONDS = 25L * 3600L;

    private DailyLimit() {
    }

    /** Counter key for the local calendar day of {@code zone} that contains {@code now}. */
    public static String keyFor(UUID walletId, ZoneId zone, Instant now) {
        return "limit:" + walletId + ":" + DateTimeFormatter.BASIC_ISO_DATE.format(LocalDate.ofInstant(now, zone));
    }

    /** Amount in 1/10,000 ILS units, so the Redis script works on integers only. */
    public static long toUnits(Money amount) {
        return amount.amount().movePointRight(Money.SCALE).longValueExact();
    }

    public static long limitUnits() {
        return toUnits(LIMIT);
    }
}
