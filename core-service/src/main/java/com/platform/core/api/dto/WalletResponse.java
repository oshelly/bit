package com.platform.core.api.dto;

import com.platform.core.domain.Wallet;

import java.math.BigDecimal;
import java.util.UUID;

public record WalletResponse(UUID walletId, String currency, BigDecimal balance) {

    public static WalletResponse from(Wallet wallet) {
        return new WalletResponse(wallet.walletId(), wallet.currency(), wallet.balance().amount());
    }
}
