package com.platform.identity.domain.port;

import com.platform.identity.domain.ClaimedOutboxEvent;
import com.platform.identity.domain.OutboxEvent;
import com.platform.identity.domain.OutboxRetryPolicy;
import com.platform.identity.domain.OutboxStatus;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

public interface OutboxStore {

    /** Appends a PENDING event. Must run in the same transaction as the state change it announces. */
    void append(OutboxEvent event);

    /**
     * Leases up to {@code limit} claimable events (oldest first) with {@code FOR UPDATE SKIP LOCKED}: events that are
     * PENDING and whose {@code locked_until} is null or in the past. Sets {@code locked_until = now + lease}.
     */
    List<ClaimedOutboxEvent> claimBatch(int limit, Duration lease);

    /** PENDING to PUBLISHED. Returns false if the event was not PENDING. */
    boolean markPublished(UUID eventId);

    /**
     * Counts a failed publication: increments {@code retry_count} and sets {@code locked_until} to the backoff, or marks
     * the event DEAD when the policy is exhausted. Returns the resulting status (the current one if not PENDING).
     */
    OutboxStatus recordFailure(UUID eventId, OutboxRetryPolicy policy);

    long countPending();
}
