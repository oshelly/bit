package com.platform.core.service;

import com.platform.core.domain.LedgerEntryDraft;
import com.platform.core.domain.Money;
import com.platform.core.domain.OutboxEvent;
import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.UserDirectoryEntry;
import com.platform.core.domain.UserRegisteredEvent;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.WalletProvisioningSettings;
import com.platform.core.domain.WalletType;
import com.platform.core.domain.port.LedgerStore;
import com.platform.core.domain.port.OutboxStore;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.UserDirectoryStore;
import com.platform.core.domain.port.WalletStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Fast unit test (no Docker) of the wallet side of the user provisioning saga, with the real DepositService. */
class WalletProvisioningServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:15:30Z");
    private static final Money INITIAL = Money.ils("1000.0000");

    private final UserDirectoryStore directory = mock(UserDirectoryStore.class);
    private final WalletStore wallets = mock(WalletStore.class);
    private final TransactionStore transactions = mock(TransactionStore.class);
    private final LedgerStore ledger = mock(LedgerStore.class);
    private final OutboxStore outbox = mock(OutboxStore.class);
    private final HistoryEventPublisher history = mock(HistoryEventPublisher.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AtomicReference<Wallet> stored = new AtomicReference<>();
    private final UserRegisteredEvent event = UserRegisteredEvent.of(UUID.randomUUID(), "+972501234567", "Dana Levi",
            "Asia/Jerusalem");

    @BeforeEach
    void setUp() {
        when(wallets.insertIfAbsent(any(Wallet.class))).thenAnswer(invocation -> {
            stored.set(invocation.getArgument(0));
            return true;
        });
        when(wallets.findByUserId(event.userId())).thenAnswer(invocation -> Optional.ofNullable(stored.get()));
        when(wallets.findTypeById(any())).thenReturn(Optional.of(WalletType.CUSTOMER));
        when(wallets.findByIdForUpdate(any())).thenAnswer(invocation -> Optional.ofNullable(stored.get()));
        when(wallets.debitFundingWallet(any(), any())).thenReturn(Money.ils("-1000.0000"));
        when(transactions.insertIfAbsent(any(Transaction.class))).thenReturn(true);
    }

    private WalletProvisioningService service(Money initialBalance) {
        DomainMetrics metrics = new DomainMetrics(registry);
        DepositService deposits = new DepositService(wallets, transactions, ledger, outbox,
                NoopTransactions.template(), metrics, history);
        return new WalletProvisioningService(directory, wallets, deposits, outbox,
                new WalletProvisioningSettings(initialBalance), NoopTransactions.template(), metrics,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private double provisioningCount(ProvisioningOutcome outcome) {
        var counter = registry.find("payments.wallet.provisioning.total").tag("outcome", outcome.name()).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void upsertsTheDirectoryRowAndCreatesTheCustomerIlsWalletWithTheUsersTimeZone() {
        ProvisioningOutcome outcome = service(INITIAL).provision(event);

        assertThat(outcome).isEqualTo(ProvisioningOutcome.PROVISIONED);
        ArgumentCaptor<UserDirectoryEntry> row = ArgumentCaptor.forClass(UserDirectoryEntry.class);
        verify(directory).upsert(row.capture());
        assertThat(row.getValue().userId()).isEqualTo(event.userId());
        assertThat(row.getValue().phoneNumber()).isEqualTo(PhoneNumber.of("+972501234567"));
        assertThat(row.getValue().fullName()).isEqualTo("Dana Levi");
        assertThat(row.getValue().timeZone()).isEqualTo(ZoneId.of("Asia/Jerusalem"));
        assertThat(row.getValue().syncedAt()).isEqualTo(NOW);
        Wallet wallet = stored.get();
        assertThat(wallet.type()).isEqualTo(WalletType.CUSTOMER);
        assertThat(wallet.userId()).isEqualTo(event.userId());
        assertThat(wallet.currency()).isEqualTo("ILS");
        assertThat(wallet.timeZone()).isEqualTo(ZoneId.of("Asia/Jerusalem"));
    }

    @Test
    void creditsTheInitialBalanceFromAFundingWalletWithABalancedDoubleEntryLedger() {
        service(INITIAL).provision(event);

        ArgumentCaptor<Wallet> credited = ArgumentCaptor.forClass(Wallet.class);
        verify(wallets).saveBalance(credited.capture());
        assertThat(credited.getValue().balance().amount()).isEqualByComparingTo("1000.0000");
        ArgumentCaptor<Transaction> deposit = ArgumentCaptor.forClass(Transaction.class);
        verify(transactions).insertIfAbsent(deposit.capture());
        assertThat(deposit.getValue().idempotencyKey()).isEqualTo("registration-credit:" + event.userId());
        assertThat(deposit.getValue().targetWalletId()).isEqualTo(stored.get().walletId());
        ArgumentCaptor<LedgerEntryDraft> entries = ArgumentCaptor.forClass(LedgerEntryDraft.class);
        verify(ledger, times(2)).append(any(), entries.capture(), any());
        assertThat(entries.getAllValues().stream().map(entry -> entry.amount().amount())
                .reduce(BigDecimal.ZERO, BigDecimal::add)).isZero();
    }

    @Test
    void announcesTheRegistrationDepositToTheHistoryReadModel() {
        service(INITIAL).provision(event);

        ArgumentCaptor<Transaction> announced = ArgumentCaptor.forClass(Transaction.class);
        verify(history).publish(announced.capture());
        assertThat(announced.getValue().type()).isEqualTo(com.platform.core.domain.TransactionType.DEPOSIT);
        assertThat(announced.getValue().targetWalletId()).isEqualTo(stored.get().walletId());
    }

    @Test
    void appendsWalletProvisionedToTheOutboxAfterTheCreditInTheSameTransaction() {
        service(INITIAL).provision(event);

        ArgumentCaptor<OutboxEvent> appended = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outbox, times(2)).append(appended.capture());
        assertThat(appended.getAllValues()).extracting(OutboxEvent::eventType)
                .containsExactly(OutboxEvent.DEPOSIT_CREATED, OutboxEvent.WALLET_PROVISIONED);
        OutboxEvent provisioned = appended.getAllValues().get(1);
        assertThat(provisioned.aggregateId()).isEqualTo(event.userId());
        assertThat(provisioned.transactionId()).isNull();
        assertThat(provisioned.payload()).contains("\"userId\":\"" + event.userId() + "\"")
                .contains("\"walletId\":\"" + stored.get().walletId() + "\"")
                .contains("\"provisionedAt\":\"2026-12-22T10:15:30Z\"");
        assertThat(provisioningCount(ProvisioningOutcome.PROVISIONED)).isEqualTo(1);
    }

    @Test
    void aZeroInitialBalanceSkipsTheCreditButStillConfirmsProvisioning() {
        service(Money.zero()).provision(event);

        verify(transactions, never()).insertIfAbsent(any());
        verify(ledger, never()).append(any(), any(), any());
        ArgumentCaptor<OutboxEvent> appended = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outbox).append(appended.capture());
        assertThat(appended.getValue().eventType()).isEqualTo(OutboxEvent.WALLET_PROVISIONED);
    }

    @Test
    void aRedeliveredEventIsAnIdempotentNoOpWithoutASecondCreditOrEvent() {
        when(wallets.insertIfAbsent(any(Wallet.class))).thenReturn(false);

        ProvisioningOutcome outcome = service(INITIAL).provision(event);

        assertThat(outcome).isEqualTo(ProvisioningOutcome.ALREADY_PROVISIONED);
        verify(directory).upsert(any());
        verify(transactions, never()).insertIfAbsent(any());
        verify(ledger, never()).append(any(), any(), any());
        verify(outbox, never()).append(any());
        assertThat(provisioningCount(ProvisioningOutcome.ALREADY_PROVISIONED)).isEqualTo(1);
    }

    @Test
    void aFailingCreditPropagatesAndNoProvisionedEventIsAppended() {
        doThrow(new IllegalStateException("db down")).when(ledger).append(any(), any(), any());

        assertThatThrownBy(() -> service(INITIAL).provision(event)).isInstanceOf(IllegalStateException.class);

        verify(outbox, never()).append(org.mockito.ArgumentMatchers.argThat(
                e -> e != null && OutboxEvent.WALLET_PROVISIONED.equals(e.eventType())));
        assertThat(provisioningCount(ProvisioningOutcome.FAILURE)).isEqualTo(1);
    }
}
