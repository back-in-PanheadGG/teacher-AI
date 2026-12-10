package com.teacherai.contract.lesson;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record LessonPatchRequest(
        @NotBlank(message = "baseVersionId 不能为空")
        String baseVersionId,
        @NotBlank(message = "blockId 不能为空")
        String blockId,
        @NotNull(message = "修改模式 mode 不能为空")
        PatchMode mode,
        @NotBlank(message = "修改内容或修改意见不能为空")
        String instructionOrContent
) {}
