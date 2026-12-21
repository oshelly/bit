package com.platform.core.domain;

/** Which side of a payment request the caller is on when listing. */
public enum PaymentRequestRole {
    INCOMING,
    OUTGOING,
    ALL
}
