package com.platform.core.domain;

/** Decides whether the (simulated) settlement of a pending transaction succeeds. */
public interface SettlementPolicy {

    boolean accepts(Transaction transaction);
}
