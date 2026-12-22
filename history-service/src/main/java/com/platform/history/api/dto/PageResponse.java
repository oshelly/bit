package com.platform.history.api.dto;

import com.platform.history.domain.PageResult;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.function.Function;

@Schema(description = "One page of results (offset pagination, zero-based).")
public record PageResponse<T>(
        @Schema(description = "The items of this page, in the documented sort order.") List<T> items,
        @Schema(description = "Zero-based page index that was requested.", example = "0") int page,
        @Schema(description = "Requested page size (1 to 100).", example = "20") int size,
        @Schema(description = "Total number of items across all pages.", example = "42") long totalElements,
        @Schema(description = "Total number of pages for this size.", example = "3") int totalPages) {

    public static <S, T> PageResponse<T> from(PageResult<S> page, Function<S, T> mapper) {
        return new PageResponse<>(page.items().stream().map(mapper).toList(), page.page(), page.size(),
                page.totalElements(), page.totalPages());
    }
}
