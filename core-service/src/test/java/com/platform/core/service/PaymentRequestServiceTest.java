package com.platform.core.service;

import com.platform.core.domain.LedgerEntryDraft;
import com.platform.core.domain.Money;
import com.platform.core.domain.OutboxEvent;
import com.platform.core.domain.PaymentRequest;
import com.platform.core.domain.PaymentRequestRole;
import com.platform.core.domain.PaymentRequestStatus;
import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.RequestHash;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.UserDirectoryEntry;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.WalletType;
import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ConflictException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.ForbiddenException;
import com.platform.core.domain.exception.InvalidRequestException;
import com.platform.core.domain.exception.PlatformException;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.LedgerStore;
import com.platform.core.domain.port.OutboxStore;
import com.platform.core.domain.port.PaymentRequestStore;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.UserDirectoryStore;
import com.platform.core.domain.port.WalletStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Fast unit test of the payment request lifecycle with mocked ports (no Docker). */
class PaymentRequestServiceTest {

    private static final String REQUESTER_PHONE = "+972501111111";
    private static final String PAYER_PHONE = "+972502222222";

    private final UserDirectoryStore users = mock(UserDirectoryStore.class);
    private final WalletStore wallets = mock(WalletStore.class);
    private final PaymentRequestStore requests = mock(PaymentRequestStore.class);
    private final TransactionStore transactions = mock(TransactionStore.class);
    private final LedgerStore ledger = mock(LedgerStore.class);
    private final OutboxStore outbox = mock(OutboxStore.class);
    private final HistoryEventPublisher history = mock(HistoryEventPublisher.class);

    private UserDirectoryEntry requester;
    private UserDirectoryEntry payer;
    private Wallet requesterWallet;
    private Wallet payerWallet;
    private PaymentRequestService service;

    @BeforeEach
    void setUp() {
        requester = directoryEntry(REQUESTER_PHONE, "Requester");
        payer = directoryEntry(PAYER_PHONE, "Payer");
        requesterWallet = Wallet.newCustomerWallet(requester.userId());
        payerWallet = Wallet.newCustomerWallet(payer.userId()).credit(Money.ils("100"));

        when(users.findByPhone(PhoneNumber.of(PAYER_PHONE))).thenReturn(Optional.of(payer));
        when(users.findByPhone(PhoneNumber.of(REQUESTER_PHONE))).thenReturn(Optional.of(requester));
        when(wallets.findByUserId(requester.userId())).thenReturn(Optional.of(requesterWallet));
        when(wallets.findByUserId(payer.userId())).thenReturn(Optional.of(payerWallet));
        when(wallets.findTypeById(any())).thenReturn(Optional.of(WalletType.CUSTOMER));
        when(wallets.findAllByIdForUpdate(any())).thenReturn(List.of(payerWallet, requesterWallet));
        when(transactions.insertIfAbsent(any(Transaction.class))).thenReturn(true);
        when(requests.findByIdempotencyKey(any(), any())).thenReturn(Optional.empty());
        when(requests.insertIfAbsent(any())).thenReturn(true);
        when(requests.markAccepted(any(), any())).thenReturn(true);
        when(requests.markRejected(any())).thenReturn(true);
        service = new PaymentRequestService(users, wallets, requests,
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

    private PaymentRequest pendingRequest() {
        return PaymentRequest.pending(requester.userId(), payer.userId(), Money.ils("40"), "lunch", "k-1",
                RequestHash.paymentRequest(payer.userId(), Money.ils("40"), "lunch"));
    }

    private PaymentRequest stored(PaymentRequest request) {
        when(requests.findByIdForUpdate(request.requestId())).thenReturn(Optional.of(request));
        return request;
    }

    // ---- create ----

    @Test
    void createStoresAPendingRequestFromTheJwtUserToThePayerFoundByPhone() {
        PaymentRequestResult result = service.create(requester.userId(), "0502222222", Money.ils("40"), " lunch ", "k-1");

        assertThat(result.replayed()).isFalse();
        PaymentRequest created = result.request();
        assertThat(created.requesterId()).isEqualTo(requester.userId());
        assertThat(created.payerId()).isEqualTo(payer.userId());
        assertThat(created.status()).isEqualTo(PaymentRequestStatus.PENDING);
        assertThat(created.note()).isEqualTo("lunch");
        verify(requests).insertIfAbsent(created);
        verify(transactions, never()).insertIfAbsent(any());
    }

    @Test
    void createBeforeTheRequestersWalletIsProvisionedIs404NamingTheUserAndStoresNothing() {
        when(wallets.findByUserId(requester.userId())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(requester.userId(), PAYER_PHONE, Money.ils("5"), null, "k"))
                .isInstanceOfSatisfying(ResourceNotFoundException.class,
                        e -> assertThat(e.detail()).isEqualTo("Wallet of user " + requester.userId() + " was not found."));
        verify(requests, never()).insertIfAbsent(any());
    }

    @Test
    void createWithAnUnknownPayerPhoneIs404NamingThePhone() {
        when(users.findByPhone(PhoneNumber.of("+972509999999"))).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(requester.userId(), "+972509999999", Money.ils("5"), null, "k"))
                .isInstanceOfSatisfying(ResourceNotFoundException.class,
                        e -> assertThat(e.detail()).contains("+972509999999"));
        verify(requests, never()).insertIfAbsent(any());
    }

    @Test
    void createForYourselfIs422SelfTransferNotAllowed() {
        assertThatThrownBy(() -> service.create(requester.userId(), REQUESTER_PHONE, Money.ils("5"), null, "k"))
                .isInstanceOfSatisfying(BusinessRuleException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.SELF_TRANSFER_NOT_ALLOWED));
        verify(requests, never()).insertIfAbsent(any());
    }

    @Test
    void identicalRetryReplaysTheStoredRequest() {
        PaymentRequest existing = pendingRequest();
        when(requests.findByIdempotencyKey(requester.userId(), "k-1")).thenReturn(Optional.of(existing));

        PaymentRequestResult result = service.create(requester.userId(), PAYER_PHONE, Money.ils("40"), "lunch", "k-1");

        assertThat(result.replayed()).isTrue();
        assertThat(result.request()).isSameAs(existing);
        verify(requests, never()).insertIfAbsent(any());
    }

    @Test
    void sameKeyWithADifferentPayloadIs409() {
        when(requests.findByIdempotencyKey(requester.userId(), "k-1")).thenReturn(Optional.of(pendingRequest()));

        assertThatThrownBy(() -> service.create(requester.userId(), PAYER_PHONE, Money.ils("41"), "lunch", "k-1"))
                .isInstanceOfSatisfying(ConflictException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED));
    }

    @Test
    void concurrentDuplicateInsertFallsBackToTheReplayPath() {
        PaymentRequest existing = pendingRequest();
        when(requests.insertIfAbsent(any())).thenReturn(false);
        when(requests.findByIdempotencyKey(requester.userId(), "k-1")).thenReturn(Optional.empty(), Optional.of(existing));

        PaymentRequestResult result = service.create(requester.userId(), PAYER_PHONE, Money.ils("40"), "lunch", "k-1");

        assertThat(result.replayed()).isTrue();
    }

    @Test
    void createValidatesKeyPhoneAmountAndNote() {
        UUID caller = requester.userId();
        assertThatThrownBy(() -> service.create(caller, PAYER_PHONE, Money.ils("5"), null, null))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.create(caller, PAYER_PHONE, Money.ils("5"), null, "x".repeat(65)))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.create(caller, "not-a-phone", Money.ils("5"), null, "k"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.create(caller, PAYER_PHONE, null, null, "k"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.create(caller, PAYER_PHONE, Money.ils("5"), "n".repeat(256), "k"))
                .isInstanceOf(InvalidRequestException.class);
    }

    // ---- accept ----

    @Test
    void acceptMovesMoneyFromPayerToRequesterAtomicallyAndLinksTheTransaction() {
        PaymentRequest request = stored(pendingRequest());

        PaymentRequestResult result = service.accept(payer.userId(), request.requestId(), "a-1");

        assertThat(result.replayed()).isFalse();
        assertThat(result.request().status()).isEqualTo(PaymentRequestStatus.ACCEPTED);
        ArgumentCaptor<Transaction> tx = ArgumentCaptor.forClass(Transaction.class);
        verify(transactions).insertIfAbsent(tx.capture());
        assertThat(tx.getValue().sourceWalletId()).isEqualTo(payerWallet.walletId());
        assertThat(tx.getValue().targetWalletId()).isEqualTo(requesterWallet.walletId());
        assertThat(tx.getValue().idempotencyKey()).isEqualTo("payment-request:" + request.requestId());
        assertThat(result.request().transactionId()).isEqualTo(tx.getValue().transactionId());
        ArgumentCaptor<LedgerEntryDraft> entries = ArgumentCaptor.forClass(LedgerEntryDraft.class);
        verify(ledger, times(2)).append(any(), entries.capture(), any());
        assertThat(entries.getAllValues().stream().map(e -> e.amount().amount())
                .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)).isZero();
        ArgumentCaptor<OutboxEvent> event = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outbox).append(event.capture());
        assertThat(event.getValue().eventType()).isEqualTo(OutboxEvent.TRANSFER_CREATED);
        verify(requests).markAccepted(request.requestId(), tx.getValue().transactionId());
    }

    @Test
    void acceptLocksTheRequestRowBeforeTheWallets() {
        PaymentRequest request = stored(pendingRequest());

        service.accept(payer.userId(), request.requestId(), "a-1");

        InOrder order = inOrder(requests, wallets);
        order.verify(requests).findByIdForUpdate(request.requestId());
        order.verify(wallets).findAllByIdForUpdate(any());
    }

    @Test
    void onlyThePayerMayAccept() {
        PaymentRequest request = stored(pendingRequest());

        for (UUID stranger : List.of(requester.userId(), UUID.randomUUID())) {
            assertThatThrownBy(() -> service.accept(stranger, request.requestId(), "a-1"))
                    .isInstanceOfSatisfying(ForbiddenException.class,
                            e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.ACCESS_DENIED));
        }
        verify(transactions, never()).insertIfAbsent(any());
        verify(requests, never()).markAccepted(any(), any());
    }

    @Test
    void acceptOfAnUnknownRequestIs404() {
        UUID id = UUID.randomUUID();
        when(requests.findByIdForUpdate(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.accept(payer.userId(), id, "a-1"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void acceptingAnAlreadyAcceptedRequestReplaysWithoutMovingMoney() {
        PaymentRequest accepted = stored(pendingRequest().accepted(UUID.randomUUID()));

        PaymentRequestResult result = service.accept(payer.userId(), accepted.requestId(), "other-key");

        assertThat(result.replayed()).isTrue();
        assertThat(result.request().status()).isEqualTo(PaymentRequestStatus.ACCEPTED);
        verify(transactions, never()).insertIfAbsent(any());
        verify(ledger, never()).append(any(), any(), any());
    }

    @Test
    void acceptingARejectedRequestIs422InvalidStateTransition() {
        PaymentRequest rejected = stored(pendingRequest().rejected());

        assertThatThrownBy(() -> service.accept(payer.userId(), rejected.requestId(), "a-1"))
                .isInstanceOfSatisfying(BusinessRuleException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_STATE_TRANSITION));
        verify(transactions, never()).insertIfAbsent(any());
    }

    @Test
    void acceptWithInsufficientFundsFailsAndLeavesTheRequestPending() {
        PaymentRequest request = stored(PaymentRequest.pending(requester.userId(), payer.userId(), Money.ils("500"),
                null, "k-2", RequestHash.paymentRequest(payer.userId(), Money.ils("500"), null)));

        assertThatThrownBy(() -> service.accept(payer.userId(), request.requestId(), "a-1"))
                .isInstanceOfSatisfying(PlatformException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INSUFFICIENT_FUNDS));
        verify(requests, never()).markAccepted(any(), any());
    }

    @Test
    void acceptRequiresAnIdempotencyKey() {
        PaymentRequest request = stored(pendingRequest());

        assertThatThrownBy(() -> service.accept(payer.userId(), request.requestId(), " "))
                .isInstanceOf(InvalidRequestException.class);
        verify(requests, never()).findByIdForUpdate(any());
    }

    // ---- reject ----

    @Test
    void payerRejectsAPendingRequest() {
        PaymentRequest request = stored(pendingRequest());

        PaymentRequestResult result = service.reject(payer.userId(), request.requestId());

        assertThat(result.request().status()).isEqualTo(PaymentRequestStatus.REJECTED);
        assertThat(result.replayed()).isFalse();
        verify(requests).markRejected(request.requestId());
        verify(transactions, never()).insertIfAbsent(any());
    }

    @Test
    void onlyThePayerMayReject() {
        PaymentRequest request = stored(pendingRequest());

        assertThatThrownBy(() -> service.reject(requester.userId(), request.requestId()))
                .isInstanceOf(ForbiddenException.class);
        verify(requests, never()).markRejected(any());
    }

    @Test
    void rejectingAnAlreadyRejectedRequestIsIdempotent() {
        PaymentRequest rejected = stored(pendingRequest().rejected());

        PaymentRequestResult result = service.reject(payer.userId(), rejected.requestId());

        assertThat(result.replayed()).isTrue();
        verify(requests, never()).markRejected(any());
    }

    @Test
    void rejectingAnAcceptedRequestIs422InvalidStateTransition() {
        PaymentRequest accepted = stored(pendingRequest().accepted(UUID.randomUUID()));

        assertThatThrownBy(() -> service.reject(payer.userId(), accepted.requestId()))
                .isInstanceOfSatisfying(BusinessRuleException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.INVALID_STATE_TRANSITION));
    }

    // ---- list ----

    @Test
    void listIsScopedToTheCallerAndDefaultsTheRoleToAll() {
        UUID caller = payer.userId();
        var page = new com.platform.core.domain.PageResult<PaymentRequest>(List.of(), 0, 20, 0);
        when(requests.findPage(caller, PaymentRequestRole.ALL, null, 0, 20)).thenReturn(page);

        assertThat(service.list(caller, null, null, 0, 20)).isSameAs(page);
    }

    @Test
    void listPassesRoleAndStatusFilters() {
        UUID caller = payer.userId();
        service.list(caller, PaymentRequestRole.INCOMING, PaymentRequestStatus.PENDING, 1, 5);

        verify(requests).findPage(caller, PaymentRequestRole.INCOMING, PaymentRequestStatus.PENDING, 1, 5);
    }

    @Test
    void listRejectsBadPaging() {
        UUID caller = payer.userId();
        assertThatThrownBy(() -> service.list(caller, null, null, -1, 20)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.list(caller, null, null, 0, 0)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.list(caller, null, null, 0, 101)).isInstanceOf(InvalidRequestException.class);
        verify(requests, never()).findPage(any(), any(), any(), anyInt(), anyInt());
    }

    private static UserDirectoryEntry directoryEntry(String phone, String name) {
        return new UserDirectoryEntry(UUID.randomUUID(), PhoneNumber.of(phone), name, ZoneId.of("Asia/Jerusalem"),
                java.time.Instant.now());
    }
}
