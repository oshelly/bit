package com.platform.history.repository;

import com.platform.history.domain.HistoryEntry;
import com.platform.history.domain.PageResult;
import com.platform.history.domain.TransactionDirection;
import com.platform.history.domain.TransactionHistoryFilter;
import com.platform.history.domain.TransactionStatus;
import com.platform.history.domain.TransactionType;
import com.platform.history.domain.port.HistoryStore;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Translates between the domain's {@link HistoryEntry} and the Spring Data row; contains no SQL. */
@Component
public class HistoryStoreAdapter implements HistoryStore {

    private final HistoryViewRepository repository;

    public HistoryStoreAdapter(HistoryViewRepository repository) {
        this.repository = repository;
    }

    @Override
    public boolean upsert(HistoryEntry entry) {
        return repository.upsert(toRow(entry));
    }

    @Override
    public PageResult<HistoryEntry> findPage(UUID ownerUserId, TransactionHistoryFilter filter, int page, int size) {
        OffsetDateTime occurredFrom = toOffset(filter.from());
        OffsetDateTime occurredTo = toOffset(filter.to());
        String transactionType = filter.type() == null ? null : filter.type().name();
        String status = filter.status() == null ? null : filter.status().name();
        long total = repository.countMatching(ownerUserId, occurredFrom, occurredTo, transactionType, status);
        List<HistoryEntry> items = repository
                .findPage(ownerUserId, occurredFrom, occurredTo, transactionType, status, size, (long) page * size)
                .stream().map(HistoryStoreAdapter::toEntry).toList();
        return new PageResult<>(items, page, size, total);
    }

    @Override
    public Optional<HistoryEntry> findByOwnerAndTransaction(UUID ownerUserId, UUID transactionId) {
        return repository.findByOwnerUserIdAndTransactionId(ownerUserId, transactionId).map(HistoryStoreAdapter::toEntry);
    }

    private static OffsetDateTime toOffset(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    static HistoryViewRow toRow(HistoryEntry entry) {
        return new HistoryViewRow(entry.ownerUserId(), entry.ownerWalletId(), entry.transactionId(),
                toOffset(entry.occurredAt()), entry.amount(), entry.currency(), entry.transactionType().name(),
                entry.direction().name(), entry.status().name(), entry.counterpartyUserId(), entry.counterpartyPhone(),
                entry.counterpartyFullName(), entry.failureReason(), entry.reversesTransactionId());
    }

    static HistoryEntry toEntry(HistoryViewRow row) {
        return new HistoryEntry(row.ownerUserId(), row.ownerWalletId(), row.transactionId(),
                row.occurredAt().toInstant(), row.amount(), row.currency().trim(),
                TransactionType.valueOf(row.transactionType()), TransactionDirection.valueOf(row.direction()),
                TransactionStatus.valueOf(row.status()), row.counterpartyUserId(), row.counterpartyPhone(),
                row.counterpartyFullName(), row.failureReason(), row.reversesTransactionId());
    }
}
