package com.platform.identity.domain;

import java.util.UUID;

/** {@code tid} is the request correlation id, stored so the asynchronous hops keep the same TID. */
public record OutboxEvent(UUID eventId, UUID aggregateId, String eventType, String payload, String tid) {

    public static final String USER_REGISTERED = "USER_REGISTERED";
}
