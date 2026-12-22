package com.platform.history.service;

import com.platform.history.domain.HistoryEntry;
import com.platform.history.domain.PageResult;
import com.platform.history.domain.TransactionHistoryFilter;
import com.platform.history.domain.TransactionStatus;
import com.platform.history.domain.TransactionType;
import com.platform.history.domain.exception.ResourceNotFoundException;
import com.platform.history.domain.port.HistoryStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

/**
 * Read side of the CQRS split. Every query is scoped to the caller's own user id (taken from the JWT) and answered from
 * the single read table: no joins, no locks, no call to another service.
 */
@Service
public class HistoryQueryService {

    private static final Logger LOGGER = LoggerFactory.getLogger(HistoryQueryService.class);

    private final HistoryStore store;
    private final HistoryMetrics metrics;

    public HistoryQueryService(HistoryStore store, HistoryMetrics metrics) {
        this.store = store;
        this.metrics = metrics;
    }

    /** Every filter argument is optional; {@code from} after {@code to} and a bad page or size are 400s raised before any query. */
    public PageResult<HistoryEntry> list(UUID callerUserId, Instant from, Instant to, TransactionType type,
                                         TransactionStatus status, int page, int size) {
        long start = System.nanoTime();
        Paging.require(page, size);
        TransactionHistoryFilter filter = TransactionHistoryFilter.of(from, to, type, status);
        PageResult<HistoryEntry> result = store.findPage(callerUserId, filter, page, size);
        metrics.recordQuery("LIST", start);
        LOGGER.debug("History of user {}: filter={} page={} size={} returned={} total={}", callerUserId, filter, page,
                size, result.items().size(), result.totalElements());
        return result;
    }

    /** Someone else's transaction and an unknown one are indistinguishable: the same 404, so existence is not revealed. */
    public HistoryEntry get(UUID callerUserId, UUID transactionId) {
        long start = System.nanoTime();
        HistoryEntry entry = store.findByOwnerAndTransaction(callerUserId, transactionId)
                .orElseThrow(() -> ResourceNotFoundException.transaction(transactionId));
        metrics.recordQuery("GET", start);
        LOGGER.debug("Transaction lookup: transaction={} type={} status={}", transactionId, entry.transactionType(),
                entry.status());
        return entry;
    }
}
