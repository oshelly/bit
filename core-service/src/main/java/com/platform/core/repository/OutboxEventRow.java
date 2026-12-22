package com.platform.core.repository;

import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Spring Data JDBC mapping of {@code wallet.outbox_events} (V5__outbox_events.sql). {@code payload} is JSONB in the
 * table; every query that returns a row selects it as {@code payload::text}.
 */
@Table(schema = "wallet", value = "outbox_events")
public record OutboxEventRow(
        @Id UUID eventId,
        UUID aggregateId,
        UUID transactionId,
        String eventType,
        String payload,
        String tid,
        int retryCount,
        OffsetDateTime createdAt) {
}
