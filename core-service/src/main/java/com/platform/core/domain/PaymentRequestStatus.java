package com.platform.core.domain;

import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ErrorCode;

/** State machine: {@code PENDING -> ACCEPTED} or {@code PENDING -> REJECTED}. Both targets are terminal. */
public enum PaymentRequestStatus {
    PENDING,
    ACCEPTED,
    REJECTED;

    public boolean canTransitionTo(PaymentRequestStatus target) {
        boolean isStillPending = this == PENDING;
        boolean movesToTerminalState = target != PENDING;
        return isStillPending && movesToTerminalState;
    }

    public PaymentRequestStatus transitionTo(PaymentRequestStatus target) {
        if (!canTransitionTo(target)) {
            throw new BusinessRuleException(ErrorCode.INVALID_STATE_TRANSITION,
                    "A " + this + " payment request cannot become " + target + ".");
        }
        return target;
    }
}
