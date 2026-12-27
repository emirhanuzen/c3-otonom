package com.otonomc3.core.user.dto;

import com.otonomc3.core.security.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.security.core.Authentication;

/** The user of the session. */
@Schema(description = "Oturumdaki kullanıcı")
public record CurrentUserDto(
		@Schema(example = "ayse") String username,
		@Schema(example = "ONAYLAYICI") Role role) {

	public static CurrentUserDto of(Authentication authentication) {
		return new CurrentUserDto(authentication.getName(), Role.of(authentication));
	}

}
