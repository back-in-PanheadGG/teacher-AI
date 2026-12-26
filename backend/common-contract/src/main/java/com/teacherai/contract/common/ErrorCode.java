package com.teacherai.contract.common;

/**
 * 跨模块统一业务错误码与 HTTP 状态码映射。
 */
public enum ErrorCode {

    SUCCESS(0, 200, "ok"),

    // 400xx 参数/校验类错误
    BAD_REQUEST(40001, 400, "参数非法"),
    UNSUPPORTED_FILE(40002, 400, "不支持的文件格式或文件过大"),
    EMPTY_MESSAGE(40003, 400, "消息内容不能为空"),
    INTENT_INCOMPLETE(40004, 400, "教学意图缺项未补齐"),
    UNSUPPORTED_EXPORT_FORMAT(40005, 400, "不支持的导出格式"),
    INVALID_DEBUG_COMMAND(40006, 400, "非法调试状态指令"),

    // 401xx / 403xx 认证、权限与安全拦截
    UNAUTHORIZED(40101, 401, "未授权或缺少教师身份标识"),
    FORBIDDEN(40300, 403, "无权访问该项目或资源"),
    SANDBOX_SECURITY_BLOCKED(40301, 403, "代码触发安全黑名单拦截"),

    // 404xx 资源不存在
    PROJECT_NOT_FOUND(40401, 404, "项目不存在"),
    TASK_NOT_FOUND(40402, 404, "异步任务不存在"),
    MATERIAL_NOT_FOUND(40403, 404, "资料不存在"),
    SESSION_NOT_FOUND(40404, 404, "备课会话不存在"),
    VERSION_NOT_FOUND(40405, 404, "课时版本不存在"),
    BLOCK_NOT_FOUND(40406, 404, "课时块或代码块不存在"),
    EXPORT_NOT_READY(40407, 404, "导出产物不存在或尚未就绪"),
    CODE_SESSION_NOT_FOUND(40408, 404, "代码调试会话不存在"),

    // 409xx 状态与并发冲突
    VERSION_CONFLICT(40901, 409, "基准版本冲突，请刷新最新版本后重试"),
    MATERIAL_PARSING_LOCKED(40902, 409, "资料正在解析中，禁止删除"),
    GENERATION_IN_PROGRESS(40903, 409, "课时正在生成中，请勿重复提交"),

    // 429xx 限流与容量上限
    SANDBOX_CAPACITY_FULL(42901, 429, "沙箱并发会话已满，请稍后再试"),
    MODEL_RATE_LIMITED(42902, 429, "模型服务触发限流，请稍后重试"),

    // 50xxx 服务端/上游错误
    INTERNAL_ERROR(50000, 500, "系统内部异常"),
    PARSE_FAILED(50201, 502, "资料解析失败"),
    TRANSCRIBE_FAILED(50202, 502, "语音转写失败"),
    MODEL_CALL_FAILED(50203, 502, "大模型调用失败"),
    UPSTREAM_NETWORK_ERROR(50302, 503, "上游服务网络不可达或连接中断"),
    ASR_UNAVAILABLE(50303, 503, "语音转写服务未配置或暂不可用"),
    MODEL_OR_SANDBOX_TIMEOUT(50401, 504, "模型或沙箱执行超时"),

    // 学习与讲授
    INVALID_LEARNING_TRANSITION(40007, 400, "非法的学习状态流转"),
    COURSE_NOT_PUBLISHED(40409, 404, "课程尚未发布或已下线"),
    SCRIPT_NOT_FOUND(40410, 404, "讲授脚本不存在"),
    LEARNING_SESSION_NOT_FOUND(40411, 404, "学习会话不存在"),
    LEARNING_STATE_CONFLICT(40904, 409, "学习状态已更新，请刷新后继续"),
    TTS_UNAVAILABLE(50301, 503, "语音合成服务未配置或暂不可用");

    private final int code;
    private final int httpStatus;
    private final String defaultMessage;

    ErrorCode(int code, int httpStatus, String defaultMessage) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public int getCode() {
        return code;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public String getDefaultMessage() {
        return defaultMessage;
    }
}
