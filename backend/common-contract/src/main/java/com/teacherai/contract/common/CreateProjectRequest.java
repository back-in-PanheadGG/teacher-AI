package com.teacherai.contract.common;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateProjectRequest(
        @NotBlank(message = "项目名称不能为空")
        @Size(max = 128, message = "项目名称长度不能超过 128 个字符")
        String name,
        @NotBlank(message = "所属学科不能为空")
        @Size(max = 64, message = "学科名称长度不能超过 64 个字符")
        String subject
) {}
