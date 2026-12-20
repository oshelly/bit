package com.platform.core.service;

/** Closed set of outcomes used as metric tag values. */
public enum Outcome {
    SUCCESS,
    DUPLICATE_SHORT_CIRCUIT,
    INSUFFICIENT_FUNDS,
    DAILY_LIMIT_EXCEEDED,
    CONFLICT,
    FAILURE
}
