package com.ransomguard.api;

public record ApiErrorResponse(Error error) {
    public static ApiErrorResponse of(String code, String message) {
        return new ApiErrorResponse(new Error(code, message));
    }

    public record Error(String code, String message) {
    }
}
