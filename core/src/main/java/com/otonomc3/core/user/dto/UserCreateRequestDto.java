package com.otonomc3.core.user.dto;

import com.otonomc3.core.security.Role;
import io.swagger.v3.oas.annotations.media.Schema;

/** Checked by UserService, not by annotations: a failed validation would log the password. */
public record UserCreateRequestDto(
		@Schema(description = "Küçük harf, rakam, nokta, alt çizgi, tire; 3-50 karakter", example = "ayse") String username,
		@Schema(description = "En az 8 karakter") String password,
		@Schema(example = "OPERATOR") Role role) {

	@Override
	public String toString() {
		return "UserCreateRequestDto[username=" + username + ", role=" + role + "]";
	}

}
