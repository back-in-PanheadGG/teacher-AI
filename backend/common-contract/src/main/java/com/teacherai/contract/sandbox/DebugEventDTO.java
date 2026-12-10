package com.teacherai.contract.sandbox;

import java.util.Map;

public record DebugEventDTO(
        String sessionId,
        DebugEventType eventType,   // PAUSED, OUTPUT, COMPLETED, TIMEOUT, ERROR
        Integer currentLine,        // 当前暂停的行号（未暂停时可为 null）
        Map<String, String> locals, // 当前栈帧可见局部变量键值对（值长度截断 ≤ 200 字符）
        String stdoutDelta,         // 本步新增标准输出
        String message              // 提示或超时/错误原因
) {}
