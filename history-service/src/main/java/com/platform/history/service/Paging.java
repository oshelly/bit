package com.platform.history.service;

import com.platform.history.domain.exception.InvalidRequestException;

/** Shared validation of the {@code page} and {@code size} query parameters. */
final class Paging {

    static final int MAX_SIZE = 100;

    private Paging() {
    }

    static void require(int page, int size) {
        if (page < 0) {
            throw InvalidRequestException.field("page", "must be 0 or greater");
        }
        boolean isSizeOutOfRange = size < 1 || size > MAX_SIZE;
        if (isSizeOutOfRange) {
            throw InvalidRequestException.field("size", "must be between 1 and " + MAX_SIZE);
        }
    }
}
