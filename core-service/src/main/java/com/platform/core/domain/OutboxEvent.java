package com.platform.core.domain;

import java.util.UUID;

/** {@code tid} is the request correlation id, stored so the asynchronous hops keep the same TID. */
public record OutboxEvent(UUID eventId, UUID aggregateId, UUID transactionId, String eventType, String payload,
                          String tid) {

    public static final String DEPOSIT_CREATED = "DEPOSIT_CREATED";
    public static final String TRANSFER_CREATED = "TRANSFER_CREATED";
}
