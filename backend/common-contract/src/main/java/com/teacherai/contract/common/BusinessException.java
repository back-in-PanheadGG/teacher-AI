package com.teacherai.contract.common;

/**
 * 跨模块统一业务异常，由 block1 的全局异常拦截器捕获并转换为标准 ApiResponse。
 */
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;
    private final Object detail;

    public BusinessException(ErrorCode errorCode) {
        super(errorCode.getDefaultMessage());
        this.errorCode = errorCode;
        this.detail = null;
    }

    public BusinessException(ErrorCode errorCode, String message) {
        super((message == null || message.isBlank()) ? errorCode.getDefaultMessage() : message);
        this.errorCode = errorCode;
        this.detail = null;
    }

    public BusinessException(ErrorCode errorCode, String message, Object detail) {
        super((message == null || message.isBlank()) ? errorCode.getDefaultMessage() : message);
        this.errorCode = errorCode;
        this.detail = detail;
    }

    public BusinessException(ErrorCode errorCode, String message, Throwable cause) {
        super((message == null || message.isBlank()) ? errorCode.getDefaultMessage() : message, cause);
        this.errorCode = errorCode;
        this.detail = null;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    public Object getDetail() {
        return detail;
    }
}
