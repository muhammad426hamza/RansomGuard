package com.ransomguard.api;

import java.util.List;

public record PageResponse<T>(List<T> items, Pagination pagination) {
    public PageResponse {
        items = List.copyOf(items);
    }

    public static <T> PageResponse<T> of(List<T> items, int limit, int offset, long total) {
        return new PageResponse<>(items,
                new Pagination(limit, offset, total, (long) offset + items.size() < total));
    }

    public record Pagination(int limit, int offset, long total, boolean hasMore) {
    }
}
