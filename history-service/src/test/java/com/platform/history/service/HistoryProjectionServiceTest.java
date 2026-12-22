package com.platform.history.service;

import com.platform.history.domain.HistoryEntry;
import com.platform.history.domain.TransactionDirection;
import com.platform.history.domain.TransactionStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static com.platform.history.HistoryFixtures.pendingTransfer;
import static com.platform.history.HistoryFixtures.systemCredit;
import static com.platform.history.HistoryFixtures.transfer;
import static com.platform.history.HistoryFixtures.withStatus;
import static org.assertj.core.api.Assertions.assertThat;

/** Fast unit test of the projection state guard: a terminal row is never overwritten by a stale or replayed event. */
class HistoryProjectionServiceTest {

    private final InMemoryHistoryStore store = new InMemoryHistoryStore();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final HistoryProjectionService service = new HistoryProjectionService(store, new HistoryMetrics(registry));
    private final UUID wallet = UUID.randomUUID();
    private final UUID transactionId = UUID.randomUUID();

    private double count(ProjectionOutcome outcome) {
        var counter = registry.find("history.projection.total").tag("outcome", outcome.name()).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void aNewEventInsertsTheRow() {
        HistoryEntry pending = pendingTransfer(wallet, transactionId);

        assertThat(service.project(pending)).isEqualTo(ProjectionOutcome.APPLIED);

        assertThat(store.row(wallet, transactionId)).contains(pending);
        assertThat(count(ProjectionOutcome.APPLIED)).isEqualTo(1);
    }

    @Test
    void aPendingRowAdvancesToCompleted() {
        HistoryEntry pending = pendingTransfer(wallet, transactionId);
        service.project(pending);

        assertThat(service.project(withStatus(pending, TransactionStatus.COMPLETED, null)))
                .isEqualTo(ProjectionOutcome.APPLIED);

        assertThat(store.row(wallet, transactionId).orElseThrow().status()).isEqualTo(TransactionStatus.COMPLETED);
    }

    @Test
    void aPendingRowAdvancesToFailedWithItsReason() {
        HistoryEntry pending = pendingTransfer(wallet, transactionId);
        service.project(pending);

        service.project(withStatus(pending, TransactionStatus.FAILED, "SETTLEMENT_REJECTED"));

        HistoryEntry row = store.row(wallet, transactionId).orElseThrow();
        assertThat(row.status()).isEqualTo(TransactionStatus.FAILED);
        assertThat(row.failureReason()).isEqualTo("SETTLEMENT_REJECTED");
    }

    @Test
    void aLatePendingEventNeverOverwritesACompletedRow() {
        HistoryEntry pending = pendingTransfer(wallet, transactionId);
        service.project(withStatus(pending, TransactionStatus.COMPLETED, null));

        assertThat(service.project(pending)).isEqualTo(ProjectionOutcome.IGNORED);

        assertThat(store.row(wallet, transactionId).orElseThrow().status()).isEqualTo(TransactionStatus.COMPLETED);
        assertThat(count(ProjectionOutcome.IGNORED)).isEqualTo(1);
    }

    @Test
    void aTerminalRowIsNeverChangedAgain() {
        HistoryEntry pending = pendingTransfer(wallet, transactionId);
        service.project(withStatus(pending, TransactionStatus.FAILED, "SETTLEMENT_REJECTED"));

        assertThat(service.project(withStatus(pending, TransactionStatus.COMPLETED, null)))
                .isEqualTo(ProjectionOutcome.IGNORED);

        assertThat(store.row(wallet, transactionId).orElseThrow().status()).isEqualTo(TransactionStatus.FAILED);
    }

    @Test
    void aRedeliveredTerminalEventIsIgnoredAndLeavesOneRow() {
        HistoryEntry completed = withStatus(pendingTransfer(wallet, transactionId), TransactionStatus.COMPLETED, null);

        service.project(completed);
        service.project(completed);

        assertThat(store.size()).isEqualTo(1);
        assertThat(count(ProjectionOutcome.APPLIED)).isEqualTo(1);
        assertThat(count(ProjectionOutcome.IGNORED)).isEqualTo(1);
    }

    @Test
    void theTwoWalletsOfATransferAreIndependentRows() {
        UUID recipientWallet = UUID.randomUUID();
        HistoryEntry outgoing = pendingTransfer(wallet, transactionId);
        HistoryEntry incoming = transfer(UUID.randomUUID(), recipientWallet, transactionId, TransactionDirection.INCOMING,
                TransactionStatus.PENDING);
        service.project(outgoing);
        service.project(incoming);

        service.project(withStatus(outgoing, TransactionStatus.COMPLETED, null));

        assertThat(store.size()).isEqualTo(2);
        assertThat(store.row(recipientWallet, transactionId).orElseThrow().status()).isEqualTo(TransactionStatus.PENDING);
    }

    @Test
    void aSystemCreditHasNoCounterparty() {
        HistoryEntry credit = systemCredit(UUID.randomUUID(), wallet);

        service.project(credit);

        HistoryEntry row = store.row(wallet, credit.transactionId()).orElseThrow();
        assertThat(row.direction()).isEqualTo(TransactionDirection.SYSTEM_CREDIT);
        assertThat(row.counterpartyUserId()).isNull();
        assertThat(row.counterpartyPhone()).isNull();
    }
}
