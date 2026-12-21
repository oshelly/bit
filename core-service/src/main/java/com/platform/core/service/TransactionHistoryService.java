package com.platform.core.service;

import com.platform.core.domain.PageResult;
import com.platform.core.domain.TransactionHistoryItem;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.WalletStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;

/** Paginated history of the caller's own wallet only: the wallet is derived from the JWT user, never from input. */
@Service
public class TransactionHistoryService {

    private static final Logger LOGGER = LoggerFactory.getLogger(TransactionHistoryService.class);

    private final WalletStore wallets;
    private final TransactionStore transactions;

    public TransactionHistoryService(WalletStore wallets, TransactionStore transactions) {
        this.wallets = wallets;
        this.transactions = transactions;
    }

    public PageResult<TransactionHistoryItem> list(UUID callerUserId, int page, int size) {
        Paging.require(page, size);
        Wallet wallet = wallets.findByUserId(callerUserId)
                .orElseThrow(() -> ResourceNotFoundException.walletOfUser(callerUserId));
        PageResult<TransactionHistoryItem> result = transactions.findHistory(wallet.walletId(), page, size);
        LOGGER.debug("History of wallet {}: page={} size={} returned={} total={}", wallet.walletId(), page, size,
                result.items().size(), result.totalElements());
        return result;
    }
}
