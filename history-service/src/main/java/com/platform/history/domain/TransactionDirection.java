package com.platform.history.domain;

/** A transaction as seen from one wallet. {@code SYSTEM_CREDIT} is money entering from a system funding wallet. */
public enum TransactionDirection {
    INCOMING,
    OUTGOING,
    SYSTEM_CREDIT;

    public static TransactionDirection of(boolean callerIsSource, boolean sourceIsFundingWallet) {
        if (callerIsSource) {
            return OUTGOING;
        }
        return sourceIsFundingWallet ? SYSTEM_CREDIT : INCOMING;
    }
}
