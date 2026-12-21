package com.platform.core.domain;

import com.platform.core.domain.exception.InvalidRequestException;

import java.util.Objects;

/** Onboarding policy: the amount credited from SYSTEM_FUNDING when a user registers (zero disables the credit). */
public record RegistrationSettings(Money initialBalance) {

    public RegistrationSettings {
        Objects.requireNonNull(initialBalance, "initialBalance");
        if (initialBalance.isNegative()) {
            throw InvalidRequestException.field("app.wallet.initial-balance", "must not be negative");
        }
    }

    public boolean hasInitialCredit() {
        return !initialBalance.isZero();
    }
}
