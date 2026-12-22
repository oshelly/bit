package com.platform.identity.repository;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Spring Data JDBC mapping of {@code identity.outbox_events} (V2__identity_outbox.sql). {@code payload} is JSONB in the
 * table; every query that returns a row selects it as {@code payload::text}.
 */
@Table(schema = "identity", value = "outbox_events")
public record OutboxEventRow(
        @Id UUID eventId,
        UUID aggregateId,
        String eventType,
        String payload,
        String tid,
        int retryCount,
        OffsetDateTime createdAt) {
}
