package com.platform.history.service;

import com.platform.history.domain.HistoryEntry;
import com.platform.history.domain.port.HistoryStore;
import com.platform.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Applies one projection event to the read model. The state guard lives in the store's single {@code INSERT ... ON
 * CONFLICT DO UPDATE ... WHERE status = 'PENDING'} statement, so it is race-free without any lock or read-before-write.
 */
@Service
public class HistoryProjectionService {

    private static final Logger LOGGER = LoggerFactory.getLogger(HistoryProjectionService.class);

    private final HistoryStore store;
    private final HistoryMetrics metrics;

    public HistoryProjectionService(HistoryStore store, HistoryMetrics metrics) {
        this.store = store;
        this.metrics = metrics;
    }

    public ProjectionOutcome project(HistoryEntry entry) {
        try (LogContext.Scope ignored = LogContext.withTags(Map.of("flow", "HISTORY_PROJECTION", "step", "UPSERT",
                "account_id", entry.ownerWalletId().toString(), "transaction_id", entry.transactionId().toString()))) {
            LOGGER.debug("Projecting {} {} {} for owner wallet {}", entry.transactionType(), entry.direction(),
                    entry.status(), entry.ownerWalletId());
            ProjectionOutcome outcome = store.upsert(entry) ? ProjectionOutcome.APPLIED : ProjectionOutcome.IGNORED;
            metrics.recordProjection(outcome);
            LOGGER.debug("Projection of transaction {} for wallet {} finished: {}", entry.transactionId(),
                    entry.ownerWalletId(), outcome);
            return outcome;
        }
    }
}
