package com.teacherai.block2.parser;

/**
 * 资料解析失败的受检语义异常（内部使用）。
 *
 * <p>Worker 捕获后统一转换为 {@code ErrorCode.PARSE_FAILED(50201)}：
 * 资料状态置 FAILED、写入 error_msg、并通过 SSE 把失败原因推给前端，
 * 但绝不把异常抛到线程池之外导致 Worker 线程崩溃。</p>
 */
public class MaterialParseException extends RuntimeException {

    public MaterialParseException(String message) {
        super(message);
    }

    public MaterialParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
