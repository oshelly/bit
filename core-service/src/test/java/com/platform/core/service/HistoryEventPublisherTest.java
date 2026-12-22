package com.platform.core.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.core.domain.FundingWallets;
import com.platform.core.domain.Money;
import com.platform.core.domain.OutboxEvent;
import com.platform.core.domain.PhoneNumber;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.TransactionStatus;
import com.platform.core.domain.UserDirectoryEntry;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.port.OutboxStore;
import com.platform.core.domain.port.UserDirectoryStore;
import com.platform.core.domain.port.WalletStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Fast unit test: one history-ready outbox event per owner wallet, enriched with the counterparty. */
class HistoryEventPublisherTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final WalletStore wallets = mock(WalletStore.class);
    private final UserDirectoryStore directory = mock(UserDirectoryStore.class);
    private final OutboxStore outbox = mock(OutboxStore.class);
    private final HistoryEventPublisher publisher = new HistoryEventPublisher(wallets, directory, outbox);

    private Wallet senderWallet;
    private Wallet recipientWallet;
    private UserDirectoryEntry sender;
    private UserDirectoryEntry recipient;

    @BeforeEach
    void setUp() {
        sender = entry("+972501111111", "Sender \"S\"");
        recipient = entry("+972502222222", "Recipient");
        senderWallet = Wallet.newCustomerWallet(sender.userId());
        recipientWallet = Wallet.newCustomerWallet(recipient.userId());
        when(wallets.findById(senderWallet.walletId())).thenReturn(Optional.of(senderWallet));
        when(wallets.findById(recipientWallet.walletId())).thenReturn(Optional.of(recipientWallet));
        when(directory.findById(sender.userId())).thenReturn(Optional.of(sender));
        when(directory.findById(recipient.userId())).thenReturn(Optional.of(recipient));
    }

    private static UserDirectoryEntry entry(String phone, String name) {
        return new UserDirectoryEntry(UUID.randomUUID(), PhoneNumber.of(phone), name, ZoneId.of("Asia/Jerusalem"),
                Instant.now());
    }

    private List<OutboxEvent> appended(int expected) {
        ArgumentCaptor<OutboxEvent> captor = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outbox, times(expected)).append(captor.capture());
        return captor.getAllValues();
    }

    private static JsonNode payload(OutboxEvent event) throws Exception {
        return JSON.readTree(event.payload());
    }

    private static JsonNode forOwner(List<OutboxEvent> events, UUID ownerWalletId) throws Exception {
        for (OutboxEvent event : events) {
            if (event.aggregateId().equals(ownerWalletId)) {
                return payload(event);
            }
        }
        throw new AssertionError("no event keyed by " + ownerWalletId);
    }

    @Test
    void depositPublishesOneSystemCreditEventForTheTargetWallet() throws Exception {
        Transaction deposit = Transaction.pendingDeposit(FundingWallets.walletIdFor(recipientWallet.walletId()),
                recipientWallet.walletId(), Money.ils("1000"), "k", "h");

        publisher.publish(deposit);

        List<OutboxEvent> events = appended(1);
        OutboxEvent event = events.get(0);
        assertThat(event.eventType()).isEqualTo(OutboxEvent.TRANSACTION_HISTORY_UPSERT);
        assertThat(event.aggregateId()).isEqualTo(recipientWallet.walletId());
        assertThat(event.transactionId()).isEqualTo(deposit.transactionId());
        JsonNode node = payload(event);
        assertThat(node.get("ownerUserId").asText()).isEqualTo(recipient.userId().toString());
        assertThat(node.get("direction").asText()).isEqualTo("SYSTEM_CREDIT");
        assertThat(node.get("transactionType").asText()).isEqualTo("DEPOSIT");
        assertThat(node.get("status").asText()).isEqualTo("PENDING");
        assertThat(node.get("counterpartyUserId").isNull()).isTrue();
        assertThat(node.get("counterpartyPhone").isNull()).isTrue();
    }

    @Test
    void transferPublishesOneOutgoingAndOneIncomingEventEachKeyedByItsOwnerWallet() throws Exception {
        Transaction transfer = Transaction.pendingTransfer(senderWallet.walletId(), recipientWallet.walletId(),
                Money.ils("40"), "k", "h");

        publisher.publish(transfer);

        List<OutboxEvent> events = appended(2);
        JsonNode outgoing = forOwner(events, senderWallet.walletId());
        assertThat(outgoing.get("direction").asText()).isEqualTo("OUTGOING");
        assertThat(outgoing.get("ownerUserId").asText()).isEqualTo(sender.userId().toString());
        assertThat(outgoing.get("counterpartyUserId").asText()).isEqualTo(recipient.userId().toString());
        assertThat(outgoing.get("counterpartyPhone").asText()).isEqualTo("+972502222222");
        assertThat(outgoing.get("counterpartyFullName").asText()).isEqualTo("Recipient");
        JsonNode incoming = forOwner(events, recipientWallet.walletId());
        assertThat(incoming.get("direction").asText()).isEqualTo("INCOMING");
        assertThat(incoming.get("status").asText()).isEqualTo("PENDING");
        assertThat(incoming.get("counterpartyPhone").asText()).isEqualTo("+972501111111");
        assertThat(incoming.get("counterpartyFullName").asText()).isEqualTo("Sender \"S\"");
        assertThat(events).allSatisfy(e -> assertThat(e.eventType()).isEqualTo(OutboxEvent.TRANSACTION_HISTORY_UPSERT));
    }

    @Test
    void settledTransferCarriesTheTerminalStatusAndTheFailureReason() throws Exception {
        Transaction transfer = Transaction.pendingTransfer(senderWallet.walletId(), recipientWallet.walletId(),
                Money.ils("40"), "k", "h").withStatus(TransactionStatus.FAILED, "SETTLEMENT_REJECTED");

        publisher.publish(transfer);

        for (OutboxEvent event : appended(2)) {
            JsonNode node = payload(event);
            assertThat(node.get("status").asText()).isEqualTo("FAILED");
            assertThat(node.get("failureReason").asText()).isEqualTo("SETTLEMENT_REJECTED");
        }
    }

    @Test
    void reversalLinksBackToTheOriginalTransaction() throws Exception {
        Transaction original = Transaction.pendingTransfer(senderWallet.walletId(), recipientWallet.walletId(),
                Money.ils("40"), "k", "h");
        Transaction reversal = Transaction.reversalOf(original);

        publisher.publish(reversal);

        List<OutboxEvent> events = appended(2);
        JsonNode toRecipient = forOwner(events, recipientWallet.walletId());
        assertThat(toRecipient.get("direction").asText()).isEqualTo("OUTGOING");
        assertThat(toRecipient.get("transactionType").asText()).isEqualTo("REVERSAL");
        assertThat(toRecipient.get("status").asText()).isEqualTo("COMPLETED");
        assertThat(toRecipient.get("reversesTransactionId").asText()).isEqualTo(original.transactionId().toString());
        assertThat(forOwner(events, senderWallet.walletId()).get("direction").asText()).isEqualTo("INCOMING");
    }

    @Test
    void aMissingDirectoryRowLeavesThePhoneAndNameEmptyButKeepsTheUserId() throws Exception {
        when(directory.findById(recipient.userId())).thenReturn(Optional.empty());
        Transaction transfer = Transaction.pendingTransfer(senderWallet.walletId(), recipientWallet.walletId(),
                Money.ils("40"), "k", "h");

        publisher.publish(transfer);

        JsonNode outgoing = forOwner(appended(2), senderWallet.walletId());
        assertThat(outgoing.get("counterpartyUserId").asText()).isEqualTo(recipient.userId().toString());
        assertThat(outgoing.get("counterpartyPhone").isNull()).isTrue();
        assertThat(outgoing.get("counterpartyFullName").isNull()).isTrue();
    }
}
