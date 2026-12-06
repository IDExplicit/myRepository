package com.aifitcoach.backend.dto;

import java.math.BigDecimal;

/** setType：normal / warmup / bodyweight / dropset / failure / timed / distance */
public record SetDto(
        BigDecimal weightKg,
        Boolean unitConverted,
        Integer reps,
        BigDecimal rpe,
        String setType,
        Integer durationSec,
        Integer distanceM,
        String note) {
}
