package com.otonomc3.core.user.dto;

import com.otonomc3.core.security.Role;
import jakarta.validation.constraints.NotNull;

public record UserRoleRequestDto(@NotNull(message = "Rol seçilmeli") Role role) {
}
