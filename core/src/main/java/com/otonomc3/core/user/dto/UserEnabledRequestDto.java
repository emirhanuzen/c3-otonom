package com.otonomc3.core.user.dto;

import jakarta.validation.constraints.NotNull;

public record UserEnabledRequestDto(@NotNull(message = "enabled verilmeli") Boolean enabled) {
}
