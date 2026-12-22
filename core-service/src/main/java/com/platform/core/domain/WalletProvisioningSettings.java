package com.platform.core.domain;

import com.platform.core.domain.exception.InvalidRequestException;

import java.util.Objects;

/** Onboarding policy: the amount credited from SYSTEM_FUNDING when a wallet is provisioned (zero disables the credit). */
public record WalletProvisioningSettings(Money initialBalance) {

    public WalletProvisioningSettings {
        Objects.requireNonNull(initialBalance, "initialBalance");
        if (initialBalance.isNegative()) {
            throw InvalidRequestException.field("app.wallet.initial-balance", "must not be negative");
        }
    }

    public boolean hasInitialCredit() {
        return !initialBalance.isZero();
    }
}
