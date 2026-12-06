package com.aifitcoach.backend.dto;

import java.util.List;

/** PUT /me/injuries：整体替换伤病列表 */
public record InjuriesRequest(List<InjuryDto> injuries) {
}
