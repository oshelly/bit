package com.platform.history.service;

import com.platform.history.domain.HistoryEntry;
import com.platform.history.domain.PageResult;
import com.platform.history.domain.TransactionDirection;
import com.platform.history.domain.TransactionStatus;
import com.platform.history.domain.TransactionType;
import com.platform.history.domain.exception.InvalidRequestException;
import com.platform.history.domain.exception.ResourceNotFoundException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Fast unit test of the read side: scoping to the caller, filters, ordering, paging and validation. */
class HistoryQueryServiceTest {

    private static final Instant BASE = Instant.parse("2026-12-01T00:00:00Z");

    private final InMemoryHistoryStore store = new InMemoryHistoryStore();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final HistoryQueryService service = new HistoryQueryService(store, new HistoryMetrics(registry));
    private final UUID user = UUID.randomUUID();
    private final UUID wallet = UUID.randomUUID();

    private HistoryEntry add(UUID owner, UUID ownerWallet, int dayOffset, TransactionType type,
                             TransactionStatus status) {
        HistoryEntry entry = new HistoryEntry(owner, ownerWallet, UUID.randomUUID(), BASE.plusSeconds(dayOffset * 86_400L),
                new BigDecimal("10.0000"), "ILS", type, TransactionDirection.OUTGOING, status, UUID.randomUUID(),
                "+972521234567", "Noam", null, null);
        store.upsert(entry);
        return entry;
    }

    @BeforeEach
    void seed() {
        add(user, wallet, 1, TransactionType.TRANSFER, TransactionStatus.COMPLETED);
        add(user, wallet, 2, TransactionType.TRANSFER, TransactionStatus.PENDING);
        add(user, wallet, 3, TransactionType.DEPOSIT, TransactionStatus.COMPLETED);
        add(user, wallet, 4, TransactionType.REVERSAL, TransactionStatus.COMPLETED);
        add(UUID.randomUUID(), UUID.randomUUID(), 5, TransactionType.TRANSFER, TransactionStatus.COMPLETED);
    }

    private PageResult<HistoryEntry> list(Instant from, Instant to, TransactionType type, TransactionStatus status,
                                          int page, int size) {
        return service.list(user, from, to, type, status, page, size);
    }

    @Test
    void listsOnlyTheCallersRowsNewestFirst() {
        PageResult<HistoryEntry> result = list(null, null, null, null, 0, 20);

        assertThat(result.totalElements()).isEqualTo(4);
        assertThat(result.items()).extracting(HistoryEntry::occurredAt).isSortedAccordingTo(java.util.Comparator.reverseOrder());
        assertThat(result.items()).allSatisfy(e -> assertThat(e.ownerUserId()).isEqualTo(user));
    }

    @Test
    void filtersByTypeAndStatusTogether() {
        PageResult<HistoryEntry> result = list(null, null, TransactionType.TRANSFER, TransactionStatus.PENDING, 0, 20);

        assertThat(result.items()).hasSize(1);
        assertThat(result.items().get(0).status()).isEqualTo(TransactionStatus.PENDING);
        assertThat(result.totalElements()).isEqualTo(1);
    }

    @Test
    void theTimeRangeIsInclusiveOnBothEnds() {
        PageResult<HistoryEntry> result = list(BASE.plusSeconds(2 * 86_400L), BASE.plusSeconds(3 * 86_400L), null, null, 0, 20);

        assertThat(result.items()).hasSize(2);
    }

    @Test
    void pagesAreStableAndTotalsDescribeTheFilteredResult() {
        PageResult<HistoryEntry> first = list(null, null, null, null, 0, 3);
        PageResult<HistoryEntry> second = list(null, null, null, null, 1, 3);

        assertThat(first.items()).hasSize(3);
        assertThat(second.items()).hasSize(1);
        assertThat(first.totalElements()).isEqualTo(4);
        assertThat(first.totalPages()).isEqualTo(2);
        List<UUID> all = new java.util.ArrayList<>(first.items().stream().map(HistoryEntry::transactionId).toList());
        all.addAll(second.items().stream().map(HistoryEntry::transactionId).toList());
        assertThat(all).doesNotHaveDuplicates();
    }

    @Test
    void aPageBeyondTheEndIsEmptyNotAnError() {
        assertThat(list(null, null, null, null, 9, 20).items()).isEmpty();
    }

    @Test
    void aUserWithoutHistoryGetsAnEmptyPage() {
        PageResult<HistoryEntry> result = service.list(UUID.randomUUID(), null, null, null, null, 0, 20);

        assertThat(result.items()).isEmpty();
        assertThat(result.totalElements()).isZero();
    }

    @Test
    void fromAfterToIsABadRequest() {
        assertThatThrownBy(() -> list(BASE.plusSeconds(10), BASE, null, null, 0, 20))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void invalidPagingIsABadRequestBeforeAnyQuery() {
        assertThatThrownBy(() -> list(null, null, null, null, -1, 20)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> list(null, null, null, null, 0, 0)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> list(null, null, null, null, 0, 101)).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void getReturnsTheCallersOwnRow() {
        HistoryEntry mine = add(user, wallet, 6, TransactionType.TRANSFER, TransactionStatus.COMPLETED);

        assertThat(service.get(user, mine.transactionId())).isEqualTo(mine);
    }

    @Test
    void anotherUsersTransactionAndAnUnknownOneAreTheSame404() {
        UUID other = UUID.randomUUID();
        HistoryEntry foreign = add(other, UUID.randomUUID(), 7, TransactionType.TRANSFER, TransactionStatus.COMPLETED);

        assertThatThrownBy(() -> service.get(user, foreign.transactionId()))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessage(new ResourceNotFoundException(null).getMessage());
        assertThatThrownBy(() -> service.get(user, UUID.randomUUID())).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void queriesAreTimedPerEndpoint() {
        list(null, null, null, null, 0, 20);

        assertThat(registry.find("history.query.duration").tag("endpoint", "LIST").timer().count()).isEqualTo(1);
    }
}
