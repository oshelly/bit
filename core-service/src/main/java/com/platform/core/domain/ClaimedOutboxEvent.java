package com.platform.core.domain;

import java.util.UUID;

/** An outbox row leased by a sweeper: it must be published, marked published, or have its failure recorded. */
public record ClaimedOutboxEvent(UUID eventId, UUID aggregateId, UUID transactionId, String eventType, String payload,
                                 String tid, int retryCount) {
}
