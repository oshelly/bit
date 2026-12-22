package com.platform.history.domain;

import java.util.List;

/** One zero-based page of results plus the total row count. */
public record PageResult<T>(List<T> items, int page, int size, long totalElements) {

    public int totalPages() {
        return size == 0 ? 0 : (int) ((totalElements + size - 1) / size);
    }
}
