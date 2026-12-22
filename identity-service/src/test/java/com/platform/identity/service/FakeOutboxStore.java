package com.platform.identity.service;

import com.platform.identity.domain.ClaimedOutboxEvent;
import com.platform.identity.domain.OutboxEvent;
import com.platform.identity.domain.OutboxRetryPolicy;
import com.platform.identity.domain.OutboxStatus;
import com.platform.identity.domain.port.OutboxStore;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** In-memory {@link OutboxStore} for fast unit tests. */
public class FakeOutboxStore implements OutboxStore {

    public final List<OutboxEvent> appended = new ArrayList<>();
    public final Map<UUID, OutboxStatus> statuses = new HashMap<>();
    public final Map<UUID, Integer> failures = new HashMap<>();

    @Override
    public void append(OutboxEvent event) {
        appended.add(event);
        statuses.put(event.eventId(), OutboxStatus.PENDING);
    }

    @Override
    public List<ClaimedOutboxEvent> claimBatch(int limit, Duration lease) {
        return appended.stream().filter(e -> statuses.get(e.eventId()) == OutboxStatus.PENDING).limit(limit)
                .map(e -> new ClaimedOutboxEvent(e.eventId(), e.aggregateId(), e.eventType(), e.payload(), e.tid(),
                        failures.getOrDefault(e.eventId(), 0)))
                .toList();
    }

    @Override
    public boolean markPublished(UUID eventId) {
        return statuses.replace(eventId, OutboxStatus.PENDING, OutboxStatus.PUBLISHED);
    }

    @Override
    public OutboxStatus recordFailure(UUID eventId, OutboxRetryPolicy policy) {
        int count = failures.merge(eventId, 1, Integer::sum);
        if (policy.isExhausted(count)) {
            statuses.put(eventId, OutboxStatus.DEAD);
        }
        return statuses.get(eventId);
    }

    @Override
    public long countPending() {
        return statuses.values().stream().filter(s -> s == OutboxStatus.PENDING).count();
    }
}
