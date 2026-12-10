package com.teacherai.block1.config;

import org.slf4j.MDC;

import java.util.UUID;

public final class TraceIdHolder {

    public static final String MDC_KEY = "traceId";
    public static final String HEADER_NAME = "X-Trace-Id";

    private TraceIdHolder() {}

    public static String getOrGenerate() {
        String existing = MDC.get(MDC_KEY);
        if (existing != null && !existing.isBlank()) {
            return existing;
        }
        String generated = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        MDC.put(MDC_KEY, generated);
        return generated;
    }

    public static String current() {
        String existing = MDC.get(MDC_KEY);
        return (existing == null || existing.isBlank()) ? getOrGenerate() : existing;
    }

    public static void set(String traceId) {
        MDC.put(MDC_KEY, traceId);
    }

    public static void clear() {
        MDC.remove(MDC_KEY);
    }
}
