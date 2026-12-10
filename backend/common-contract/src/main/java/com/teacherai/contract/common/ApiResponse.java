package com.teacherai.contract.common;

import java.time.Instant;

/**
 * 全局统一 REST 响应包装体。
 */
public record ApiResponse<T>(
        int code,
        String message,
        T data,
        String traceId,
        long timestamp
) {
    public static <T> ApiResponse<T> ok(T data, String traceId) {
        return new ApiResponse<>(ErrorCode.SUCCESS.getCode(), ErrorCode.SUCCESS.getDefaultMessage(), data, traceId, Instant.now().toEpochMilli());
    }

    public static <T> ApiResponse<T> ok(T data) {
        return ok(data, null);
    }

    public static <T> ApiResponse<T> error(int code, String message, T data, String traceId) {
        return new ApiResponse<>(code, message, data, traceId, Instant.now().toEpochMilli());
    }

    public static <T> ApiResponse<T> error(ErrorCode errorCode, String message, T data, String traceId) {
        return new ApiResponse<>(
                errorCode.getCode(),
                (message == null || message.isBlank()) ? errorCode.getDefaultMessage() : message,
                data,
                traceId,
                Instant.now().toEpochMilli()
        );
    }
}
