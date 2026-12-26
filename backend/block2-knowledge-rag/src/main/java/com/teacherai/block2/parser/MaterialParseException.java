package com.teacherai.block2.parser;

import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;

/**
 * 资料解析与存储失败的语义异常（继承 {@link BusinessException}，避免同步调用时落入 HTTP 500）。
 *
 * <p>Worker 捕获后统一转换为 {@code ErrorCode.PARSE_FAILED(50201)}：
 * 资料状态置 FAILED、写入 error_msg、并通过 SSE 把失败原因推给前端。</p>
 */
public class MaterialParseException extends BusinessException {

    public MaterialParseException(String message) {
        super(ErrorCode.PARSE_FAILED, message);
    }

    public MaterialParseException(String message, Throwable cause) {
        super(ErrorCode.PARSE_FAILED, message, cause);
    }
}
