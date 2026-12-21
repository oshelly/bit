package com.platform.core.domain;

import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ErrorCode;

/** Pure P2P transfer invariants that depend on both wallets. */
public final class TransferRules {

    private TransferRules() {
    }

    /** A transfer is only allowed between wallets that hold the same currency. */
    public static void requireSameCurrency(Wallet source, Wallet target) {
        requireSameCurrency(source.currency(), target.currency());
    }

    static void requireSameCurrency(String sourceCurrency, String targetCurrency) {
        if (!sourceCurrency.equals(targetCurrency)) {
            throw new BusinessRuleException(ErrorCode.CURRENCY_MISMATCH,
                    "Cannot transfer between different currencies: source is '" + sourceCurrency
                            + "' and target is '" + targetCurrency + "'");
        }
    }
}
