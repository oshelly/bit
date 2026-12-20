package com.platform.core.service;

import com.platform.core.domain.exception.InvalidRequestException;

/** Validation of the mandatory {@code Idempotency-Key} header (the column is VARCHAR(64)). */
final class IdempotencyKeys {

    private static final int MAX_LENGTH = 64;
    private static final String HEADER = "Idempotency-Key";

    private IdempotencyKeys() {
    }

    static void require(String key) {
        if (key == null || key.isBlank()) {
            throw InvalidRequestException.missingHeader(HEADER);
        }
        if (key.length() > MAX_LENGTH) {
            throw InvalidRequestException.field(HEADER, "must be at most " + MAX_LENGTH + " characters");
        }
    }
}
