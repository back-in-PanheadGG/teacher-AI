package com.teacherai.contract.lesson;

import jakarta.validation.constraints.NotNull;

public record LessonExportRequest(
        @NotNull(message = "导出格式 format 不能为空")
        ExportFormat format
) {}
