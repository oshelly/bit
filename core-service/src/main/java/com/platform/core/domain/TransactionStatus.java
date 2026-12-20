package com.platform.core.domain;

import com.platform.core.domain.exception.BusinessRuleException;

/** State machine: {@code PENDING -> COMPLETED} or {@code PENDING -> FAILED}. Both targets are terminal. */
public enum TransactionStatus {
    PENDING,
    COMPLETED,
    FAILED;

    public boolean isTerminal() {
        return this != PENDING;
    }

    public boolean canTransitionTo(TransactionStatus target) {
        return this == PENDING && target != PENDING;
    }

    public TransactionStatus transitionTo(TransactionStatus target) {
        if (!canTransitionTo(target)) {
            throw new BusinessRuleException();
        }
        return target;
    }
}
