package com.aifitcoach.backend.dto;

import java.util.List;

public record ExerciseDto(
        String rawName,
        String exerciseId,
        String name,
        MatchDto match,
        List<String> muscles,
        String caution,
        String note,
        List<SetDto> sets) {
}
