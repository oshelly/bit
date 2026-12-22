package com.platform.core.repository;

import com.platform.core.domain.ClaimedOutboxEvent;
import com.platform.core.domain.OutboxEvent;
import com.platform.core.domain.OutboxRetryPolicy;
import com.platform.core.domain.OutboxStatus;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.OutboxStore;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Translates the outbox port to {@link OutboxEventRepository}; contains no SQL. */
@Repository
public class OutboxStoreAdapter implements OutboxStore {

    private static final int SINGLE_ROW = 1;
    private static final double MILLIS_PER_SECOND = 1000.0;

    private final OutboxEventRepository outboxEventRepository;

    public OutboxStoreAdapter(OutboxEventRepository outboxEventRepository) {
        this.outboxEventRepository = outboxEventRepository;
    }

    @Override
    public void append(OutboxEvent event) {
        outboxEventRepository.append(event.eventId(), event.aggregateId(), event.transactionId(), event.eventType(),
                event.payload(), event.tid());
    }

    @Override
    public List<ClaimedOutboxEvent> claimBatch(int limit, Duration lease) {
        return outboxEventRepository.claimBatch(limit, lease.toMillis() / MILLIS_PER_SECOND).stream()
                .sorted(Comparator.comparing(OutboxEventRow::createdAt))
                .map(row -> new ClaimedOutboxEvent(row.eventId(), row.aggregateId(), row.transactionId(),
                        row.eventType(), row.payload(), row.tid(), row.retryCount()))
                .toList();
    }

    @Override
    public boolean markPublished(UUID eventId) {
        return outboxEventRepository.markPublished(eventId) == SINGLE_ROW;
    }

    @Override
    public OutboxStatus recordFailure(UUID eventId, OutboxRetryPolicy policy) {
        OutboxProgressRow progress = outboxEventRepository.lockProgress(eventId)
                .orElseThrow(ResourceNotFoundException::new);
        OutboxStatus currentStatus = OutboxStatus.valueOf(progress.status());
        boolean isAlreadyResolved = currentStatus != OutboxStatus.PENDING;
        if (isAlreadyResolved) {
            return currentStatus;
        }
        int failureCount = progress.retryCount() + 1;
        if (policy.isExhausted(failureCount)) {
            outboxEventRepository.markDead(eventId, failureCount);
            return OutboxStatus.DEAD;
        }
        double backoffSeconds = policy.backoffAfter(failureCount).toMillis() / MILLIS_PER_SECOND;
        outboxEventRepository.scheduleRetry(eventId, failureCount, backoffSeconds);
        return OutboxStatus.PENDING;
    }

    @Override
    public long countPending() {
        return outboxEventRepository.countPending();
    }
}
