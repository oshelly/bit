package com.platform.core.domain.port;

import com.platform.core.domain.ClaimedOutboxEvent;
import com.platform.core.domain.OutboxEvent;
import com.platform.core.domain.OutboxRetryPolicy;
import com.platform.core.domain.OutboxStatus;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

public interface OutboxStore {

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
