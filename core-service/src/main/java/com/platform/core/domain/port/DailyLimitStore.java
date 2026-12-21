package com.platform.core.domain.port;

import com.platform.core.domain.LimitReservation;
import com.platform.core.domain.Money;

import java.time.ZoneId;
import java.util.UUID;

/**
 * Daily outgoing-transfer counter. The calendar day is the local day of the wallet's {@code timeZone}.
 * Implementations fail closed when the backing store is unavailable.
 */
public interface DailyLimitStore {

    /**
     * Ingress gate: read-only, advisory. Throws {@code DAILY_LIMIT_EXCEEDED} if {@code used + amount} exceeds the
     * limit, or an unavailable {@code ExternalDependencyException} if the store cannot be read.
     */
    void checkWithinLimit(UUID walletId, ZoneId timeZone, Money amount);

    /**
     * Authoritative atomic check-and-increment. Returns a reservation only when the increment is confirmed.
     * Any exception means the outcome must be treated as unknown and must not be compensated.
     */
    LimitReservation commit(UUID walletId, ZoneId timeZone, Money amount);

    /** Decrements a previously confirmed reservation (the database transaction definitively rolled back). */
    void compensate(LimitReservation reservation);
}
