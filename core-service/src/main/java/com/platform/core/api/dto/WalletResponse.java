package com.platform.core.api.dto;

import com.platform.core.domain.Wallet;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record WalletResponse(UUID walletId, String customerId, String currency, BigDecimal balance, String timeZone,
                             Instant createdAt) {

    public static WalletResponse from(Wallet wallet) {
        return new WalletResponse(wallet.walletId(), wallet.customerId(), wallet.currency(),
                wallet.balance().amount(), wallet.timeZone().getId(), wallet.createdAt());
    }
}
