package com.platform.history.repository;

import com.platform.history.HistoryFixtures;
import com.platform.history.domain.HistoryEntry;
import com.platform.history.domain.PageResult;
import com.platform.history.domain.TransactionHistoryFilter;
import com.platform.history.domain.TransactionStatus;
import com.platform.history.domain.TransactionType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;

import java.lang.reflect.Method;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Fast unit test (no Docker): the adapter maps rows and arguments; the upsert statement keeps its state guard. */
class HistoryStoreAdapterTest {

    private final HistoryViewRepository repository = mock(HistoryViewRepository.class);
    private final HistoryStoreAdapter adapter = new HistoryStoreAdapter(repository);
    private final UUID ownerUserId = UUID.randomUUID();
    private final UUID ownerWalletId = UUID.randomUUID();
    private final UUID transactionId = UUID.randomUUID();

    private static String upsertStatement() throws NoSuchMethodException {
        Method upsertMethod = java.util.Arrays.stream(HistoryViewRepository.class.getMethods())
                .filter(method -> method.getName().equals("upsertRow")).findFirst().orElseThrow();
        assertThat(upsertMethod.isAnnotationPresent(Modifying.class)).isTrue();
        return upsertMethod.getAnnotation(Query.class).value();
    }

    @Test
    void theUpsertStatementOnlyOverwritesAPendingRow() throws Exception {
        String statement = upsertStatement();

        assertThat(statement).contains("ON CONFLICT (owner_wallet_id, transaction_id) DO UPDATE");
        assertThat(statement).contains("WHERE history.transaction_history_view.status = 'PENDING'");
    }

    @Test
    void theUpsertStatementNeverRewritesTheImmutableColumns() throws Exception {
        String updateClause = upsertStatement().substring(upsertStatement().indexOf("DO UPDATE"));

        assertThat(updateClause).doesNotContain("amount =", "occurred_at =", "owner_user_id =", "transaction_type =",
                "direction =", "currency =");
    }

    @Test
    void upsertReportsWhetherTheStateGuardLetTheEventThrough() {
        HistoryEntry entry = HistoryFixtures.pendingTransfer(ownerWalletId, transactionId);
        when(repository.upsert(any())).thenReturn(true, false);

        assertThat(adapter.upsert(entry)).isTrue();
        assertThat(adapter.upsert(entry)).isFalse();
    }

    @Test
    void upsertMapsEveryColumnIncludingTheUtcTimestamp() {
        HistoryEntry entry = HistoryFixtures.pendingTransfer(ownerWalletId, transactionId);

        adapter.upsert(entry);

        ArgumentCaptor<HistoryViewRow> row = ArgumentCaptor.forClass(HistoryViewRow.class);
        verify(repository).upsert(row.capture());
        assertThat(row.getValue().ownerWalletId()).isEqualTo(ownerWalletId);
        assertThat(row.getValue().transactionId()).isEqualTo(transactionId);
        assertThat(row.getValue().occurredAt().toInstant()).isEqualTo(HistoryFixtures.T0);
        assertThat(row.getValue().status()).isEqualTo("PENDING");
        assertThat(row.getValue().transactionType()).isEqualTo("TRANSFER");
        assertThat(row.getValue().counterpartyPhone()).isEqualTo("+972521234567");
    }

    @Test
    void findPageTranslatesTheFilterAndTheOffset() {
        Instant from = Instant.parse("2026-12-01T00:00:00Z");
        Instant to = Instant.parse("2026-12-31T00:00:00Z");
        TransactionHistoryFilter filter = TransactionHistoryFilter.of(from, to, TransactionType.TRANSFER, TransactionStatus.COMPLETED);
        HistoryEntry entry = HistoryFixtures.pendingTransfer(ownerWalletId, transactionId);
        when(repository.countMatching(any(), any(), any(), any(), any())).thenReturn(41L);
        when(repository.findPage(any(), any(), any(), any(), any(), anyInt(), anyLong()))
                .thenReturn(List.of(HistoryStoreAdapter.toRow(entry)));

        PageResult<HistoryEntry> result = adapter.findPage(ownerUserId, filter, 2, 20);

        verify(repository).findPage(eq(ownerUserId), eq(from.atOffset(java.time.ZoneOffset.UTC)),
                eq(to.atOffset(java.time.ZoneOffset.UTC)), eq("TRANSFER"), eq("COMPLETED"), eq(20), eq(40L));
        assertThat(result.totalElements()).isEqualTo(41);
        assertThat(result.totalPages()).isEqualTo(3);
        assertThat(result.items()).containsExactly(entry);
    }

    @Test
    void findPageWithoutFiltersPassesNulls() {
        when(repository.findPage(any(), any(), any(), any(), any(), anyInt(), anyLong())).thenReturn(List.of());

        adapter.findPage(ownerUserId, TransactionHistoryFilter.none(), 0, 20);

        verify(repository).countMatching(ownerUserId, (OffsetDateTime) null, null, null, null);
    }

    @Test
    void findByOwnerAndTransactionMapsTheRowBack() {
        HistoryEntry entry = HistoryFixtures.pendingTransfer(ownerWalletId, transactionId);
        when(repository.findByOwnerUserIdAndTransactionId(entry.ownerUserId(), transactionId))
                .thenReturn(Optional.of(HistoryStoreAdapter.toRow(entry)));

        assertThat(adapter.findByOwnerAndTransaction(entry.ownerUserId(), transactionId)).contains(entry);
        assertThat(adapter.findByOwnerAndTransaction(entry.ownerUserId(), UUID.randomUUID())).isEmpty();
    }
}
