package com.teacherai.block1.config;

/**
 * 轻量级当前教师线程上下文，用于跨模块项目归属权限校验。
 */
public final class TeacherContext {

    public static final String DEFAULT_TEACHER_ID = "teacher-demo-01";
    private static final ThreadLocal<String> CURRENT_TEACHER = new ThreadLocal<>();

    private TeacherContext() {}

    public static void setTeacherId(String teacherId) {
        CURRENT_TEACHER.set(teacherId);
    }

    public static String getTeacherId() {
        String id = CURRENT_TEACHER.get();
        return (id == null || id.isBlank()) ? DEFAULT_TEACHER_ID : id;
    }

    public static void clear() {
        CURRENT_TEACHER.remove();
    }
}
