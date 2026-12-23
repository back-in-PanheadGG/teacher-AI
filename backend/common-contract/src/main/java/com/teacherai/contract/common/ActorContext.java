package com.teacherai.contract.common;

public record ActorContext(
        String actorId,
        UserRole role,
        String teacherId,
        String studentId,
        String fanyaUserId,
        String fanyaCourseId,
        boolean embedded
) {
    public boolean isStudent() {
        return role == UserRole.STUDENT;
    }

    public boolean isTeacher() {
        return role == UserRole.TEACHER;
    }

    public String effectiveId() {
        String id = isStudent() ? studentId : isTeacher() ? teacherId : null;
        return id == null || id.isBlank() ? actorId : id;
    }
}
