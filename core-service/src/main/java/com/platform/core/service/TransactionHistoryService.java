package com.platform.core.service;

import com.platform.core.domain.PageResult;
import com.platform.core.domain.TransactionHistoryFilter;
import com.platform.core.domain.TransactionHistoryItem;
import com.platform.core.domain.TransactionStatus;
import com.platform.core.domain.TransactionType;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.TransactionStore;
import com.platform.core.domain.port.WalletStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

/** Paginated, optionally filtered history of the caller's own wallet only: the wallet is derived from the JWT user. */
@Service
public class TransactionHistoryService {

    private static final Logger LOGGER = LoggerFactory.getLogger(TransactionHistoryService.class);

    private final WalletStore wallets;
    private final TransactionStore transactions;

    public TransactionHistoryService(WalletStore wallets, TransactionStore transactions) {
        this.wallets = wallets;
        this.transactions = transactions;
    }

    /** Every filter argument is optional; {@code from} after {@code to} is a 400 raised before any query. */
    public PageResult<TransactionHistoryItem> list(UUID callerUserId, Instant from, Instant to, TransactionType type,
                                                   TransactionStatus status, int page, int size) {
        Paging.require(page, size);
        TransactionHistoryFilter filter = TransactionHistoryFilter.of(from, to, type, status);
        Wallet wallet = wallets.findByUserId(callerUserId)
                .orElseThrow(() -> ResourceNotFoundException.walletOfUser(callerUserId));
        PageResult<TransactionHistoryItem> result = transactions.findHistory(wallet.walletId(), filter, page, size);
        LOGGER.debug("History of wallet {}: filter={} page={} size={} returned={} total={}", wallet.walletId(), filter,
                page, size, result.items().size(), result.totalElements());
        return result;
    }
}
