package com.platform.core.api.dto;

import com.platform.core.domain.Wallet;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.UUID;

@Schema(description = "The caller's wallet.")
public record WalletResponse(
        @Schema(description = "Wallet id.", example = "7a9d1c34-2b6e-4f08-8a53-c1e4d9b07f26") UUID walletId,
        @Schema(description = "Currency. Always `ILS`.", example = "ILS") String currency,
        @Schema(description = "Current balance (never negative, 4 decimal places).", example = "974.7500") BigDecimal balance) {

    public static WalletResponse from(Wallet wallet) {
        return new WalletResponse(wallet.walletId(), wallet.currency(), wallet.balance().amount());
    }
}
