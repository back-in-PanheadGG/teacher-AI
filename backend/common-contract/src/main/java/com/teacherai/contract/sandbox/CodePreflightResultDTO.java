package com.teacherai.contract.sandbox;

/**
 * 代码沙箱兼容性预检结果 DTO（用于课程生成与局部修改阶段的静默 AST / 语法预检）。
 */
public record CodePreflightResultDTO(
        boolean valid,
        String rule,
        Integer line,
        String message
) {
    public static CodePreflightResultDTO ok() {
        return new CodePreflightResultDTO(true, null, null, "");
    }

    public static CodePreflightResultDTO fail(String rule, Integer line, String message) {
        return new CodePreflightResultDTO(false, rule, line, message);
    }
}
