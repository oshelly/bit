package com.platform.identity.domain;

import java.time.Duration;

/** Exponential backoff {@code min(base * 2^(failures-1), cap)} and the failure count after which an event is DEAD. */
public record OutboxRetryPolicy(Duration base, Duration cap, int maxRetries) {

    private static final int MAX_SHIFT = 30;

    public Duration backoffAfter(int failures) {
        int shift = Math.min(Math.max(failures - 1, 0), MAX_SHIFT);
        Duration backoff = base.multipliedBy(1L << shift);
        return backoff.compareTo(cap) > 0 ? cap : backoff;
    }

    public boolean isExhausted(int failures) {
        return failures >= maxRetries;
    }
}
