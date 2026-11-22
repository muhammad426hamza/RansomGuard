package com.ransomguard.api;

public record PaginationRequest(int limit, int offset) {
    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 1_000;

    public PaginationRequest {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new InvalidApiRequestException("limit must be between 1 and " + MAX_LIMIT);
        }
        if (offset < 0) {
            throw new InvalidApiRequestException("offset must be zero or greater");
        }
    }
}
