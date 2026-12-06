package com.aifitcoach.backend.dto;

import java.util.List;

/** 结合用户档案的个性化提示。suitable 为 false 或 cautions 非空时要醒目展示 */
public record EquipmentPersonalizationDto(
        Boolean suitable,
        List<String> personalNotes,
        List<String> modifications,
        List<String> cautions) {
}
