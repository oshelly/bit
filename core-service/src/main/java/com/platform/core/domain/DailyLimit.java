package com.platform.core.domain;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/** Daily outgoing P2P limit: 5,000.0000 ILS per wallet per Asia/Jerusalem calendar day. */
public final class DailyLimit {

    public static final Money LIMIT = Money.ils("5000");
    public static final ZoneId ZONE = ZoneId.of("Asia/Jerusalem");
    /** 25 hours: the local day plus a margin that covers the DST switch. */
    public static final long TTL_SECONDS = 25L * 3600L;

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZONE);

    private DailyLimit() {
    }

    public static String keyFor(UUID walletId, Instant now) {
        return "limit:" + walletId + ":" + DAY.format(now);
    }

    /** Amount in 1/10,000 ILS units, so the Redis script works on integers only. */
    public static long toUnits(Money amount) {
        return amount.amount().movePointRight(Money.SCALE).longValueExact();
    }

    public static long limitUnits() {
        return toUnits(LIMIT);
    }
}
