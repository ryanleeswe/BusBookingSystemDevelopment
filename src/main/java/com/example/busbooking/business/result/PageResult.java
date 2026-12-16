package com.example.busbooking.business.result;

import java.util.List;
import java.util.Objects;

/** Framework-independent result for a single slice of a business query. */
public record PageResult<T>(List<T> content, int page, int size, long totalElements) {
    public PageResult {
        content = List.copyOf(Objects.requireNonNull(content, "content"));
        if (page < 0 || size < 1 || totalElements < 0) {
            throw new IllegalArgumentException("Invalid page result metadata");
        }
    }

    public long totalPages() {
        return totalElements / size + (totalElements % size == 0 ? 0 : 1);
    }

    public boolean first() {
        return page == 0;
    }

    public boolean last() {
        return (long) page + 1 >= totalPages();
    }
}
