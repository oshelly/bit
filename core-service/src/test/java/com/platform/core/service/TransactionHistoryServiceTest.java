package com.platform.core.service;

import com.platform.core.domain.Money;
import com.platform.core.domain.PageResult;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.TransactionHistoryItem;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.exception.InvalidRequestException;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.WalletStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TransactionHistoryServiceTest {

    private final WalletStore wallets = mock(WalletStore.class);
    private final TransactionStore transactions = mock(TransactionStore.class);
    private final TransactionHistoryService service = new TransactionHistoryService(wallets, transactions);

    @Test
    void readsTheHistoryOfTheCallersOwnWallet() {
        UUID userId = UUID.randomUUID();
        Wallet wallet = Wallet.newCustomerWallet(userId);
        PageResult<TransactionHistoryItem> page = new PageResult<>(List.of(), 2, 10, 0);
        when(wallets.findByUserId(userId)).thenReturn(Optional.of(wallet));
        when(transactions.findHistory(wallet.walletId(), 2, 10)).thenReturn(page);

        assertThat(service.list(userId, 2, 10)).isSameAs(page);
    }

    @Test
    void callerWithoutAWalletIsA404() {
        UUID userId = UUID.randomUUID();
        when(wallets.findByUserId(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.list(userId, 0, 20)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void rejectsNegativePageAndOutOfRangeSizeWithoutQuerying() {
        UUID userId = UUID.randomUUID();
        assertThatThrownBy(() -> service.list(userId, -1, 20)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.list(userId, 0, 0)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.list(userId, 0, 101)).isInstanceOf(InvalidRequestException.class);
        verify(transactions, never()).findHistory(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyInt());
    }
}
