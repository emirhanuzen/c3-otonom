package com.otonomc3.core.user.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record UserPasswordRequestDto(@Schema(description = "En az 8 karakter") String password) {

	@Override
	public String toString() {
		return "UserPasswordRequestDto[]";
	}

}
