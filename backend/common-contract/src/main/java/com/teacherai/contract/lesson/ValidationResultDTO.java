package com.teacherai.contract.lesson;

import java.util.List;

public record ValidationResultDTO(
        boolean valid,
        List<String> errors
) {
    public static ValidationResultDTO ok() {
        return new ValidationResultDTO(true, List.of());
    }

    public static ValidationResultDTO fail(List<String> errors) {
        return new ValidationResultDTO(false, errors);
    }
}
