package com.platform.core.service;

import com.platform.core.domain.PageResult;
import com.platform.core.domain.TransactionHistoryFilter;
import com.platform.core.domain.TransactionHistoryItem;
import com.platform.core.domain.TransactionStatus;
import com.platform.core.domain.TransactionType;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.exception.InvalidRequestException;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.WalletStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TransactionHistoryServiceTest {

    private static final Instant FROM = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-31T23:59:59Z");

    private final WalletStore wallets = mock(WalletStore.class);
    private final TransactionStore transactions = mock(TransactionStore.class);
    private final TransactionHistoryService service = new TransactionHistoryService(wallets, transactions);

    private UUID userId;
    private Wallet wallet;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        wallet = Wallet.newCustomerWallet(userId);
        when(wallets.findByUserId(userId)).thenReturn(Optional.of(wallet));
        when(transactions.findHistory(any(), any(), anyInt(), anyInt())).thenReturn(new PageResult<>(List.of(), 0, 20, 0));
    }

    @Test
    void readsTheHistoryOfTheCallersOwnWalletWithoutFilters() {
        PageResult<TransactionHistoryItem> page = new PageResult<>(List.of(), 2, 10, 0);
        when(transactions.findHistory(wallet.walletId(), TransactionHistoryFilter.none(), 2, 10)).thenReturn(page);

        assertThat(service.list(userId, null, null, null, null, 2, 10)).isSameAs(page);
    }

    @Test
    void passesAValidDateRangeAndCriteriaToTheStore() {
        PageResult<TransactionHistoryItem> page = new PageResult<>(List.of(), 0, 20, 0);
        TransactionHistoryFilter expected = TransactionHistoryFilter.of(FROM, TO, TransactionType.TRANSFER,
                TransactionStatus.COMPLETED);
        when(transactions.findHistory(wallet.walletId(), expected, 0, 20)).thenReturn(page);

        assertThat(service.list(userId, FROM, TO, TransactionType.TRANSFER, TransactionStatus.COMPLETED, 0, 20))
                .isSameAs(page);
    }

    @Test
    void passesASingleBoundAndEachCriterionAlone() {
        service.list(userId, FROM, null, null, null, 0, 20);
        service.list(userId, null, TO, null, null, 0, 20);
        service.list(userId, null, null, TransactionType.DEPOSIT, null, 0, 20);
        service.list(userId, null, null, null, TransactionStatus.PENDING, 0, 20);

        verify(transactions).findHistory(wallet.walletId(), TransactionHistoryFilter.of(FROM, null, null, null), 0, 20);
        verify(transactions).findHistory(wallet.walletId(), TransactionHistoryFilter.of(null, TO, null, null), 0, 20);
        verify(transactions).findHistory(wallet.walletId(),
                TransactionHistoryFilter.of(null, null, TransactionType.DEPOSIT, null), 0, 20);
        verify(transactions).findHistory(wallet.walletId(),
                TransactionHistoryFilter.of(null, null, null, TransactionStatus.PENDING), 0, 20);
    }

    @Test
    void anInstantEqualOnBothBoundsIsAccepted() {
        service.list(userId, FROM, FROM, null, null, 0, 20);

        verify(transactions).findHistory(wallet.walletId(), TransactionHistoryFilter.of(FROM, FROM, null, null), 0, 20);
    }

    @Test
    void fromAfterToIsAnInvalidRequestAndNothingIsQueried() {
        assertThatThrownBy(() -> service.list(userId, TO, FROM, null, null, 0, 20))
                .isInstanceOfSatisfying(InvalidRequestException.class,
                        e -> assertThat(e.errors()).containsKey("from"));

        verify(transactions, never()).findHistory(any(), any(), anyInt(), anyInt());
    }

    @Test
    void callerWithoutAWalletIsA404() {
        UUID other = UUID.randomUUID();
        when(wallets.findByUserId(other)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.list(other, null, null, null, null, 0, 20))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void rejectsNegativePageAndOutOfRangeSizeWithoutQuerying() {
        assertThatThrownBy(() -> service.list(userId, null, null, null, null, -1, 20)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.list(userId, null, null, null, null, 0, 0)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.list(userId, null, null, null, null, 0, 101)).isInstanceOf(InvalidRequestException.class);

        verify(transactions, never()).findHistory(any(), any(), anyInt(), anyInt());
    }
}
