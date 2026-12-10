package com.teacherai.contract.lesson;

import java.util.List;

public record LessonCandidateDTO(
        String title,
        List<String> learningObjectives,
        String targetAudience,
        Integer durationMinutes,
        List<LessonBlockDTO> blocks
) {}
