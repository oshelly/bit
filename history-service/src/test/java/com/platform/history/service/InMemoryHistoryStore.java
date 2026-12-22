package com.platform.history.service;

import com.platform.history.domain.HistoryEntry;
import com.platform.history.domain.PageResult;
import com.platform.history.domain.TransactionHistoryFilter;
import com.platform.history.domain.TransactionStatus;
import com.platform.history.domain.port.HistoryStore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * In-memory implementation of the {@link HistoryStore} contract for fast unit tests: the same state guard as the SQL
 * upsert (an existing row changes only while it is PENDING) and the same ordering, filtering and paging rules.
 */
public class InMemoryHistoryStore implements HistoryStore {

    private final Map<String, HistoryEntry> rows = new LinkedHashMap<>();

    private static String keyOf(UUID ownerWalletId, UUID transactionId) {
        return ownerWalletId + "/" + transactionId;
    }

    @Override
    public boolean upsert(HistoryEntry entry) {
        HistoryEntry existingRow = rows.get(keyOf(entry.ownerWalletId(), entry.transactionId()));
        boolean isNewRow = existingRow == null;
        boolean isStillPending = !isNewRow && existingRow.status() == TransactionStatus.PENDING;
        boolean mayWrite = isNewRow || isStillPending;
        if (mayWrite) {
            rows.put(keyOf(entry.ownerWalletId(), entry.transactionId()), entry);
        }
        return mayWrite;
    }

    public Optional<HistoryEntry> row(UUID ownerWalletId, UUID transactionId) {
        return Optional.ofNullable(rows.get(keyOf(ownerWalletId, transactionId)));
    }

    public int size() {
        return rows.size();
    }

    @Override
    public PageResult<HistoryEntry> findPage(UUID ownerUserId, TransactionHistoryFilter filter, int page, int size) {
        List<HistoryEntry> matches = new ArrayList<>(rows.values().stream()
                .filter(entry -> entry.ownerUserId().equals(ownerUserId))
                .filter(entry -> filter.from() == null || !entry.occurredAt().isBefore(filter.from()))
                .filter(entry -> filter.to() == null || !entry.occurredAt().isAfter(filter.to()))
                .filter(entry -> filter.type() == null || entry.transactionType() == filter.type())
                .filter(entry -> filter.status() == null || entry.status() == filter.status())
                .toList());
        matches.sort(Comparator.comparing(HistoryEntry::occurredAt).thenComparing(HistoryEntry::transactionId).reversed());
        int firstIndex = Math.min(page * size, matches.size());
        int lastIndex = Math.min(firstIndex + size, matches.size());
        return new PageResult<>(matches.subList(firstIndex, lastIndex), page, size, matches.size());
    }

    @Override
    public Optional<HistoryEntry> findByOwnerAndTransaction(UUID ownerUserId, UUID transactionId) {
        return rows.values().stream()
                .filter(entry -> entry.ownerUserId().equals(ownerUserId) && entry.transactionId().equals(transactionId))
                .findFirst();
    }
}
