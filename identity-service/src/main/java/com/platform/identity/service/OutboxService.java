package com.platform.identity.service;

import com.platform.identity.domain.ClaimedOutboxEvent;
import com.platform.identity.domain.OutboxSettings;
import com.platform.identity.domain.OutboxStatus;
import com.platform.identity.domain.port.OutboxStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

/**
 * Short local transactions around the outbox rows. Kafka I/O never happens inside any of these transactions:
 * the sweeper claims (commit), publishes, and then acknowledges or records the failure (separate commits).
 */
@Service
public class OutboxService {

    private static final Logger LOGGER = LoggerFactory.getLogger(OutboxService.class);

    private final OutboxStore store;
    private final OutboxSettings settings;
    private final TransactionTemplate transactionTemplate;
    private final DomainMetrics metrics;

    public OutboxService(OutboxStore store, OutboxSettings settings, TransactionTemplate transactionTemplate,
                         DomainMetrics metrics) {
        this.store = store;
        this.settings = settings;
        this.transactionTemplate = transactionTemplate;
        this.metrics = metrics;
    }

    public List<ClaimedOutboxEvent> claimBatch() {
        List<ClaimedOutboxEvent> batch =
                transactionTemplate.execute(status -> store.claimBatch(settings.batchSize(), settings.lease()));
        boolean hasClaimedEvents = batch != null && !batch.isEmpty();
        if (hasClaimedEvents) {
            // Only non-empty claims are logged: the sweeper polls every 100 ms.
            LOGGER.debug("Outbox claim: {} event(s) leased for {}", batch.size(), settings.lease());
        }
        return batch;
    }

    public boolean markPublished(UUID eventId) {
        boolean marked = Boolean.TRUE.equals(transactionTemplate.execute(status -> store.markPublished(eventId)));
        if (marked) {
            metrics.recordOutboxPublication(Outcome.SUCCESS);
        }
        return marked;
    }

    public OutboxStatus recordFailure(UUID eventId) {
        OutboxStatus status = transactionTemplate.execute(transactionStatus -> store.recordFailure(eventId, settings.retryPolicy()));
        metrics.recordOutboxPublication(Outcome.FAILURE);
        if (status == OutboxStatus.DEAD) {
            metrics.recordOutboxDead();
            LOGGER.error("Outbox event exhausted its retries and is DEAD; manual attention required");
        }
        return status;
    }

    public void refreshPendingGauge() {
        metrics.updateOutboxPending(store.countPending());
    }
}
