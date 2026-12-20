package com.platform.core.api.dto;

import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.UUID;

public record TransferRequest(@NotNull UUID sourceWalletId, @NotNull UUID targetWalletId, @NotNull BigDecimal amount) {
}
