package com.aifitcoach.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** displayName 可空，缺省用「开发者」；上限和 app_user.display_name 的列宽一致 */
public record DevLoginRequest(@Size(max = 100, message = "displayName 最长 100 字") String displayName) {
}
