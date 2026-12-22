package com.platform.identity.service;

/** Closed set of authentication outcomes used as a metric tag value. */
public enum AuthOutcome {
    SUCCESS,
    DUPLICATE,
    BAD_CREDENTIALS,
    FAILURE
}
