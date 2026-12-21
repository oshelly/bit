package com.platform.core.domain;

import com.platform.core.domain.exception.InvalidRequestException;

import java.time.Instant;

/**
 * Optional criteria of a history query. {@code from} and {@code to} are inclusive bounds on the creation instant;
 * every criterion may be {@code null} (not applied).
 */
public record TransactionHistoryFilter(Instant from, Instant to, TransactionType type, TransactionStatus status) {

    private static final TransactionHistoryFilter NONE = new TransactionHistoryFilter(null, null, null, null);

    public static TransactionHistoryFilter none() {
        return NONE;
    }

    /** {@code from} after {@code to} is an input error (HTTP 400); {@code from} equal to {@code to} is allowed. */
    public static TransactionHistoryFilter of(Instant from, Instant to, TransactionType type, TransactionStatus status) {
        if (from != null && to != null && from.isAfter(to)) {
            throw InvalidRequestException.field("from", "must not be after 'to'");
        }
        return new TransactionHistoryFilter(from, to, type, status);
    }
}
