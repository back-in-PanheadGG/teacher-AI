package com.teacherai.contract.common;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

public record ProjectDTO(
        String projectId,
        String name,
        String subject,
        String ownerId,
        Instant createdAt,
        Instant updatedAt
) {}
