package com.platform.core.service;

/** Result of settling one transaction; also the bounded {@code outcome} tag of {@code payments.settlement.total}. */
public enum SettlementOutcome {
    COMPLETED,
    ALREADY_SETTLED,
    REVERSED,
    REVERSAL_BLOCKED
}
