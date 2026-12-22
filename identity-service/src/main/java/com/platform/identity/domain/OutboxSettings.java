package com.platform.identity.domain;

import java.time.Duration;

/** Sweeper tuning: batch size, lease length, Kafka acknowledgement timeout and the retry policy. */
public record OutboxSettings(int batchSize, Duration lease, Duration publishTimeout, OutboxRetryPolicy retryPolicy) {
}
