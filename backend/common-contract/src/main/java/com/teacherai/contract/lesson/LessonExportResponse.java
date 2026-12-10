package com.teacherai.contract.lesson;

public record LessonExportResponse(
        String exportId,
        String taskId,
        String status,
        String downloadUrl
) {}
