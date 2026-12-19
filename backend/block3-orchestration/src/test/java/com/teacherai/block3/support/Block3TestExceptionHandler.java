package com.teacherai.block3.support;

import com.teacherai.contract.common.ApiResponse;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 测试上下文里模拟 block1 全局异常处理器的 HTTP 映射，验证业务错误码契约。 */
@RestControllerAdvice
public class Block3TestExceptionHandler {

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Object>> handleBusinessException(BusinessException exception) {
        ErrorCode errorCode = exception.getErrorCode();
        return ResponseEntity.status(HttpStatusCode.valueOf(errorCode.getHttpStatus()))
                .body(ApiResponse.error(errorCode, exception.getMessage(), exception.getDetail(), "test-trace"));
    }
}
