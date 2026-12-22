package com.platform.core.service;

import com.platform.core.domain.Money;
import com.platform.core.domain.SettlementPolicy;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.TransactionStatus;
import com.platform.core.domain.TransactionType;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.port.LedgerStore;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.WalletStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Fast unit test: every settlement state change announces itself to the history read model. */
class SettlementServiceTest {

    private final TransactionStore transactions = mock(TransactionStore.class);
    private final WalletStore wallets = mock(WalletStore.class);
    private final LedgerStore ledger = mock(LedgerStore.class);
    private final SettlementPolicy policy = mock(SettlementPolicy.class);
    private final HistoryEventPublisher history = mock(HistoryEventPublisher.class);

    private Wallet sender;
    private Wallet recipient;
    private Transaction pending;
    private SettlementService service;

    @BeforeEach
    void setUp() {
        sender = Wallet.newCustomerWallet(java.util.UUID.randomUUID()).credit(Money.ils("100"));
        recipient = Wallet.newCustomerWallet(java.util.UUID.randomUUID()).credit(Money.ils("100"));
        pending = Transaction.pendingTransfer(sender.walletId(), recipient.walletId(), Money.ils("40"), "k", "h");
        when(transactions.findById(pending.transactionId())).thenReturn(Optional.of(pending));
        when(wallets.findAllByIdForUpdate(any())).thenReturn(List.of(sender, recipient));
        when(transactions.insertIfAbsent(any(Transaction.class))).thenReturn(true);
        service = new SettlementService(transactions, wallets, ledger, policy, NoopTransactions.template(),
                new DomainMetrics(new SimpleMeterRegistry()), history);
    }

    @Test
    void acceptedSettlementPublishesTheCompletedTransaction() {
        when(policy.accepts(pending)).thenReturn(true);
        when(transactions.markCompletedIfPending(pending.transactionId())).thenReturn(true);

        assertThat(service.settle(pending.transactionId())).isEqualTo(SettlementOutcome.COMPLETED);

        ArgumentCaptor<Transaction> published = ArgumentCaptor.forClass(Transaction.class);
        verify(history).publish(published.capture());
        assertThat(published.getValue().transactionId()).isEqualTo(pending.transactionId());
        assertThat(published.getValue().status()).isEqualTo(TransactionStatus.COMPLETED);
    }

    @Test
    void aRedeliveredAcceptanceThatChangedNothingPublishesNothing() {
        when(policy.accepts(pending)).thenReturn(true);
        when(transactions.markCompletedIfPending(pending.transactionId())).thenReturn(false);

        assertThat(service.settle(pending.transactionId())).isEqualTo(SettlementOutcome.ALREADY_SETTLED);

        verify(history, never()).publish(any());
    }

    @Test
    void anAlreadySettledTransactionPublishesNothing() {
        when(transactions.findById(pending.transactionId()))
                .thenReturn(Optional.of(pending.withStatus(TransactionStatus.COMPLETED, null)));

        assertThat(service.settle(pending.transactionId())).isEqualTo(SettlementOutcome.ALREADY_SETTLED);

        verify(history, never()).publish(any());
    }

    @Test
    void aReversalPublishesTheFailedOriginalAndTheCompletedReversal() {
        when(policy.accepts(pending)).thenReturn(false);
        when(transactions.markFailedIfPending(eq(pending.transactionId()), any())).thenReturn(true);

        assertThat(service.settle(pending.transactionId())).isEqualTo(SettlementOutcome.REVERSED);

        ArgumentCaptor<Transaction> published = ArgumentCaptor.forClass(Transaction.class);
        verify(history, times(2)).publish(published.capture());
        Transaction failed = published.getAllValues().get(0);
        assertThat(failed.transactionId()).isEqualTo(pending.transactionId());
        assertThat(failed.status()).isEqualTo(TransactionStatus.FAILED);
        assertThat(failed.failureReason()).isEqualTo("SETTLEMENT_REJECTED");
        Transaction reversal = published.getAllValues().get(1);
        assertThat(reversal.type()).isEqualTo(TransactionType.REVERSAL);
        assertThat(reversal.status()).isEqualTo(TransactionStatus.COMPLETED);
        assertThat(reversal.reversesTransactionId()).isEqualTo(pending.transactionId());
    }

    @Test
    void aBlockedReversalPublishesNothing() {
        Wallet brokeRecipient = Wallet.newCustomerWallet(recipient.userId());
        Transaction toBroke = Transaction.pendingTransfer(sender.walletId(), brokeRecipient.walletId(), Money.ils("40"), "k2", "h2");
        when(transactions.findById(toBroke.transactionId())).thenReturn(Optional.of(toBroke));
        when(wallets.findAllByIdForUpdate(any())).thenReturn(List.of(sender, brokeRecipient));
        when(policy.accepts(toBroke)).thenReturn(false);

        assertThat(service.settle(toBroke.transactionId())).isEqualTo(SettlementOutcome.REVERSAL_BLOCKED);

        verify(history, never()).publish(any());
    }
}
