package com.teacherai.contract.lesson;

import java.util.List;

public record ExercisePayloadDTO(
        String question,
        List<ExerciseOptionDTO> options,
        String correctKey,
        String explanation,
        String triggerHint
) {
    public ExercisePayloadDTO {
        options = options == null ? null : List.copyOf(options);
    }
}
