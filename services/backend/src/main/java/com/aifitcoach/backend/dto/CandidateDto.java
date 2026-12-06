package com.aifitcoach.backend.dto;

import java.util.List;

/**
 * 动作有歧义时的一个候选。muscles 和 caution 是「选了它之后该入库的值」：用户选中后，
 * 前端把 exerciseId 设成 id、name 设成 name，muscles 和 caution 设成它带的值，再入库（业务后端照卡片原样保存）。
 */
public record CandidateDto(String id, String name, List<String> muscles, String caution) {

    public CandidateDto {
        // 2026-12-06 之前入库的候选只有 id 和 name，读出来 muscles 是 null：统一成 []，前端拿到的始终是数组
        muscles = muscles == null ? List.of() : muscles;
    }
}
