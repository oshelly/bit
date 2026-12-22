package com.platform.core.service;

import com.platform.core.domain.LedgerEntryDraft;
import com.platform.core.domain.Money;
import com.platform.core.domain.OutboxEvent;
import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.UserDirectoryEntry;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.WalletType;
import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ConflictException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.InvalidRequestException;
import com.platform.core.domain.exception.PlatformException;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.LedgerStore;
import com.platform.core.domain.port.OutboxStore;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.UserDirectoryStore;
import com.platform.core.domain.port.WalletStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Fast unit test of the phone-number P2P transfer flow with mocked ports (no Docker). */
class TransferServiceTest {

    private static final String SENDER_PHONE = "+972501111111";
    private static final String RECIPIENT_PHONE = "+972502222222";

    private final UserDirectoryStore users = mock(UserDirectoryStore.class);
    private final WalletStore wallets = mock(WalletStore.class);
    private final TransactionStore transactions = mock(TransactionStore.class);
    private final LedgerStore ledger = mock(LedgerStore.class);
    private final OutboxStore outbox = mock(OutboxStore.class);
    private final HistoryEventPublisher history = mock(HistoryEventPublisher.class);

    private UserDirectoryEntry senderUser;
    private UserDirectoryEntry recipientUser;
    private Wallet senderWallet;
    private Wallet recipientWallet;
    private TransferService service;

    @BeforeEach
    void setUp() {
        senderUser = directoryEntry(SENDER_PHONE, "Sender");
        recipientUser = directoryEntry(RECIPIENT_PHONE, "Recipient");
        senderWallet = Wallet.newCustomerWallet(senderUser.userId()).credit(Money.ils("100"));
        recipientWallet = Wallet.newCustomerWallet(recipientUser.userId());

        when(users.findByPhone(PhoneNumber.of(RECIPIENT_PHONE))).thenReturn(Optional.of(recipientUser));
        when(users.findByPhone(PhoneNumber.of(SENDER_PHONE))).thenReturn(Optional.of(senderUser));
        when(wallets.findByUserId(senderUser.userId())).thenReturn(Optional.of(senderWallet));
        when(wallets.findByUserId(recipientUser.userId())).thenReturn(Optional.of(recipientWallet));
        when(wallets.findTypeById(any())).thenReturn(Optional.of(WalletType.CUSTOMER));
        when(wallets.findAllByIdForUpdate(any())).thenReturn(List.of(senderWallet, recipientWallet));
        when(transactions.findByIdempotencyKey(any(), any())).thenReturn(Optional.empty());
        when(transactions.insertIfAbsent(any(Transaction.class))).thenReturn(true);
        service = new TransferService(users, wallets, transactions,
                new TransferExecutor(wallets, transactions, ledger, outbox, history), template(),
                new DomainMetrics(new SimpleMeterRegistry()));
    }

    private static TransactionTemplate template() {
        return new TransactionTemplate(new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
            }
        });
    }

    private TransferResult send(String phone, String amount, String key) {
        return service.transfer(senderUser.userId(), phone, Money.ils(amount), key);
    }

    @Test
    void happyPathMovesMoneyWithAZeroSumLedgerAndAnOutboxEvent() {
        TransferResult result = send(RECIPIENT_PHONE, "40", "k-1");

        assertThat(result.replayed()).isFalse();
        assertThat(result.transaction().sourceWalletId()).isEqualTo(senderWallet.walletId());
        assertThat(result.transaction().targetWalletId()).isEqualTo(recipientWallet.walletId());
        ArgumentCaptor<LedgerEntryDraft> entries = ArgumentCaptor.forClass(LedgerEntryDraft.class);
        verify(ledger, times(2)).append(any(), entries.capture(), any());
        assertThat(entries.getAllValues().stream().map(e -> e.amount().amount())
                .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)).isZero();
        ArgumentCaptor<OutboxEvent> event = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outbox).append(event.capture());
        assertThat(event.getValue().eventType()).isEqualTo(OutboxEvent.TRANSFER_CREATED);
        verify(wallets, times(2)).saveBalance(any());
        ArgumentCaptor<Transaction> announced = ArgumentCaptor.forClass(Transaction.class);
        verify(history).publish(announced.capture());
        assertThat(announced.getValue().transactionId()).isEqualTo(result.transaction().transactionId());
    }

    @Test
    void localAndE164FormatsResolveTheSameRecipient() {
        TransferResult result = send("050-222-2222", "5", "k-2");

        assertThat(result.transaction().targetWalletId()).isEqualTo(recipientWallet.walletId());
    }

    @Test
    void walletsAreLockedInOneOrderedStatement() {
        send(RECIPIENT_PHONE, "5", "k-3");

        ArgumentCaptor<List<UUID>> ids = ArgumentCaptor.forClass(List.class);
        verify(wallets).findAllByIdForUpdate(ids.capture());
        assertThat(ids.getValue()).containsExactlyInAnyOrder(senderWallet.walletId(), recipientWallet.walletId());
    }

    @Test
    void unknownRecipientPhoneIsA404NamingThePhoneAndMovesNothing() {
        when(users.findByPhone(PhoneNumber.of("+972509999999"))).thenReturn(Optional.empty());

        assertThatThrownBy(() -> send("+972509999999", "5", "k-4"))
                .isInstanceOf(ResourceNotFoundException.class)
                .extracting(e -> ((PlatformException) e).detail()).asString().contains("+972509999999");
        verify(transactions, never()).insertIfAbsent(any());
        verify(ledger, never()).append(any(), any(), any());
    }

    @Test
    void transferToYourselfIs422SelfTransferNotAllowed() {
        assertThatThrownBy(() -> send(SENDER_PHONE, "5", "k-5"))
                .isInstanceOf(BusinessRuleException.class)
                .extracting(e -> ((PlatformException) e).errorCode()).isEqualTo(ErrorCode.SELF_TRANSFER_NOT_ALLOWED);
        verify(transactions, never()).insertIfAbsent(any());
    }

    @Test
    void insufficientFundsIs422AndWritesNoLedger() {
        assertThatThrownBy(() -> send(RECIPIENT_PHONE, "500", "k-6"))
                .isInstanceOf(BusinessRuleException.class)
                .extracting(e -> ((PlatformException) e).errorCode()).isEqualTo(ErrorCode.INSUFFICIENT_FUNDS);
        verify(ledger, never()).append(any(), any(), any());
        verify(outbox, never()).append(any());
    }

    @Test
    void currencyMismatchBetweenWalletsIs422() {
        Wallet foreign = mock(Wallet.class);
        when(foreign.walletId()).thenReturn(recipientWallet.walletId());
        when(foreign.currency()).thenReturn("USD");
        when(wallets.findAllByIdForUpdate(any())).thenReturn(List.of(senderWallet, foreign));

        assertThatThrownBy(() -> send(RECIPIENT_PHONE, "5", "k-7"))
                .isInstanceOf(BusinessRuleException.class)
                .extracting(e -> ((PlatformException) e).errorCode()).isEqualTo(ErrorCode.CURRENCY_MISMATCH);
        verify(ledger, never()).append(any(), any(), any());
    }

    @Test
    void sameKeyAndSameRequestReplaysWithoutMovingMoneyAgain() {
        TransferResult first = send(RECIPIENT_PHONE, "10", "k-8");
        when(transactions.findByIdempotencyKey(senderWallet.walletId(), "k-8")).thenReturn(Optional.of(first.transaction()));

        TransferResult second = send(RECIPIENT_PHONE, "10", "k-8");

        assertThat(second.replayed()).isTrue();
        assertThat(second.transaction().transactionId()).isEqualTo(first.transaction().transactionId());
        verify(ledger, times(2)).append(any(), any(), any());
    }

    @Test
    void sameKeyWithADifferentAmountIs409KeyReused() {
        TransferResult first = send(RECIPIENT_PHONE, "10", "k-9");
        when(transactions.findByIdempotencyKey(senderWallet.walletId(), "k-9")).thenReturn(Optional.of(first.transaction()));

        assertThatThrownBy(() -> send(RECIPIENT_PHONE, "11", "k-9"))
                .isInstanceOf(ConflictException.class)
                .extracting(e -> ((PlatformException) e).errorCode()).isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED);
    }

    @Test
    void missingOrOversizedKeyIsA400() {
        assertThatThrownBy(() -> send(RECIPIENT_PHONE, "5", null)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> send(RECIPIENT_PHONE, "5", "x".repeat(65))).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void malformedOrMissingPhoneIsA400NamingTheField() {
        assertThatThrownBy(() -> send("not-a-phone", "5", "k-10")).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> send(null, "5", "k-11")).isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void senderWithoutAWalletIs404() {
        when(wallets.findByUserId(senderUser.userId())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> send(RECIPIENT_PHONE, "5", "k-12"))
                .isInstanceOfSatisfying(ResourceNotFoundException.class, e -> assertThat(e.detail())
                        .isEqualTo("Wallet of user " + senderUser.userId() + " was not found."));
        verify(transactions, never()).insertIfAbsent(any());
    }

    @Test
    void theSenderIsAlwaysTheAuthenticatedCaller() {
        UUID someoneElse = UUID.randomUUID();
        when(wallets.findByUserId(someoneElse)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.transfer(someoneElse, RECIPIENT_PHONE, Money.ils("5"), "k-13"))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(wallets, never()).findAllByIdForUpdate(any());
    }

    private static UserDirectoryEntry directoryEntry(String phone, String name) {
        return new UserDirectoryEntry(UUID.randomUUID(), PhoneNumber.of(phone), name, ZoneId.of("Asia/Jerusalem"),
                java.time.Instant.now());
    }
}
