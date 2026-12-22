package com.platform.identity.domain;

import com.platform.identity.domain.exception.BusinessRuleException;
import com.platform.identity.domain.exception.ErrorCode;

/**
 * Provisioning saga state of a user: {@code PROVISIONING} until the wallet side confirms, then {@code ACTIVE}
 * (terminal). An illegal move is {@code INVALID_STATE_TRANSITION}.
 */
public enum UserStatus {
    PROVISIONING,
    ACTIVE;

    public UserStatus activate() {
        if (this != PROVISIONING) {
            throw new BusinessRuleException(ErrorCode.INVALID_STATE_TRANSITION,
                    "A user in status " + this + " cannot be activated.");
        }
        return ACTIVE;
    }
}
