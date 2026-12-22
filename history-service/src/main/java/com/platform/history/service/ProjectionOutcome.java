package com.platform.history.service;

/** Closed outcome set of one projected event (a bounded metric tag). */
public enum ProjectionOutcome {
    /** The row was inserted or advanced. */
    APPLIED,
    /** Duplicate, stale or out-of-order event: the state guard left the stored row untouched. */
    IGNORED
}
