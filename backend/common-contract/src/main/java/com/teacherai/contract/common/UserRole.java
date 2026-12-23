package com.teacherai.contract.common;

public enum UserRole {
    TEACHER,
    STUDENT;

    public static UserRole fromHeader(String raw) {
        return "STUDENT".equalsIgnoreCase(raw) ? STUDENT : TEACHER;
    }
}
