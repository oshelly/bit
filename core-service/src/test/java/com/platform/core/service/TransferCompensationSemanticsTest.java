package com.platform.core.service;

import com.platform.core.domain.LimitReservation;
import com.platform.core.domain.Money;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.WalletType;
import com.platform.core.domain.exception.ConflictException;
import com.platform.core.domain.port.DailyLimitStore;
import com.platform.core.domain.port.LedgerStore;
import com.platform.core.domain.port.OutboxStore;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.WalletStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Pins how Spring reports transaction completion to the limit compensation hook. */
class TransferCompensationSemanticsTest {

    private final WalletStore wallets = mock(WalletStore.class);
    private final TransactionStore transactions = mock(TransactionStore.class);
    private final LedgerStore ledger = mock(LedgerStore.class);
    private final OutboxStore outbox = mock(OutboxStore.class);
    private final DailyLimitStore limits = mock(DailyLimitStore.class);

    private UUID sourceId;
    private UUID targetId;
    private UUID callerId;
    private final LimitReservation reservation = new LimitReservation("limit:k", 100_000L);

    @BeforeEach
    void stubHappyPath() {
        Wallet source = Wallet.newCustomerWallet(java.util.UUID.randomUUID()).credit(Money.ils("100"));
        Wallet target = Wallet.newCustomerWallet(java.util.UUID.randomUUID());
        sourceId = source.walletId();
        callerId = source.userId();
        targetId = target.walletId();
        when(wallets.findTypeById(any())).thenReturn(Optional.of(WalletType.CUSTOMER));
        when(transactions.findByIdempotencyKey(any(), any())).thenReturn(Optional.empty());
        when(transactions.insertIfAbsent(any(Transaction.class))).thenReturn(true);
        when(wallets.findAllByIdForUpdate(any())).thenReturn(List.of(source, target));
        when(wallets.findById(sourceId)).thenReturn(Optional.of(source));
        when(limits.commit(any(), any(), any())).thenReturn(reservation);
    }

    private TransferService serviceWith(Supplier<RuntimeException> commitFailure) {
        AbstractPlatformTransactionManager manager = new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                RuntimeException failure = commitFailure == null ? null : commitFailure.get();
                if (failure != null) {
                    throw failure;
                }
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
            }
        };
        return new TransferService(wallets, transactions, ledger, outbox, limits, new TransactionTemplate(manager),
                new DomainMetrics(new SimpleMeterRegistry()));
    }

    private void transfer(TransferService service) {
        service.transfer(callerId, sourceId, targetId, Money.ils("10"), "key-1");
    }

    @Test
    void gateAndCommitUseTheSourceWalletTimeZone() {
        java.time.ZoneId tokyo = java.time.ZoneId.of("Asia/Tokyo");
        Wallet source = Wallet.newCustomerWallet(java.util.UUID.randomUUID(), tokyo).credit(Money.ils("100"));
        Wallet target = Wallet.newCustomerWallet(java.util.UUID.randomUUID(), java.time.ZoneId.of("America/New_York"));
        sourceId = source.walletId();
        callerId = source.userId();
        targetId = target.walletId();
        when(wallets.findById(sourceId)).thenReturn(Optional.of(source));
        when(wallets.findAllByIdForUpdate(any())).thenReturn(List.of(source, target));

        transfer(serviceWith(null));

        verify(limits).checkWithinLimit(sourceId, tokyo, Money.ils("10"));
        verify(limits).commit(sourceId, tokyo, Money.ils("10"));
    }

    @Test
    void successfulCommitDoesNotCompensate() {
        transfer(serviceWith(null));

        verify(limits, never()).compensate(any());
    }

    @Test
    void exceptionBeforeCommitRollsBackAndCompensatesOnce() {
        doThrow(new ConflictException()).when(ledger).append(any(), any(), any());

        assertThatThrownBy(() -> transfer(serviceWith(null))).isInstanceOf(ConflictException.class);

        verify(limits, times(1)).compensate(reservation);
    }

    @Test
    void definitiveDatabaseRejectionAtCommitCompensates() {
        assertThatThrownBy(() -> transfer(serviceWith(() -> new DataIntegrityViolationException("deferred check"))))
                .isInstanceOf(DataIntegrityViolationException.class);

        verify(limits, times(1)).compensate(reservation);
    }

    @Test
    void unknownCommitOutcomeNeverCompensates() {
        assertThatThrownBy(() -> transfer(serviceWith(() -> new TransactionSystemException("connection lost"))))
                .isInstanceOf(TransactionSystemException.class);

        verify(limits, never()).compensate(any());
    }

    @Test
    void failureBeforeTheLimitCommitNeverCompensates() {
        when(limits.commit(any(), any(), any())).thenThrow(
                com.platform.core.domain.exception.ExternalDependencyException.unavailable());

        assertThatThrownBy(() -> transfer(serviceWith(null)))
                .isInstanceOf(com.platform.core.domain.exception.ExternalDependencyException.class);

        verify(limits, never()).compensate(any());
        assertThat(true).isTrue();
    }
}
