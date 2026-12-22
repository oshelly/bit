package com.platform.history.domain;

import com.platform.history.domain.exception.BusinessRuleException;

/** State machine: {@code PENDING -> COMPLETED} or {@code PENDING -> FAILED}. Both targets are terminal. */
public enum TransactionStatus {
    PENDING,
    COMPLETED,
    FAILED;

    public boolean isTerminal() {
        return this != PENDING;
    }

    public boolean canTransitionTo(TransactionStatus target) {
        boolean isStillPending = this == PENDING;
        boolean movesToTerminalState = target != PENDING;
        return isStillPending && movesToTerminalState;
    }

    public TransactionStatus transitionTo(TransactionStatus target) {
        if (!canTransitionTo(target)) {
            throw new BusinessRuleException();
        }
        return target;
    }
}
