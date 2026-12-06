package com.aifitcoach.backend.dto;

import java.math.BigDecimal;
import java.util.List;

/** match.status：exact / alias / fuzzy / ambiguous / unknown；ambiguous 时 candidates 给出带 ID 的候选 */
public record MatchDto(String id, String name, String status, BigDecimal score, List<CandidateDto> candidates) {
}
