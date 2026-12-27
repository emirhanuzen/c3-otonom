package com.otonomc3.core.user.dto;

import java.time.Instant;

import com.otonomc3.core.security.Role;
import io.swagger.v3.oas.annotations.media.Schema;

/** A user, without anything about the password. */
@Schema(description = "Kullanıcı")
public record UserDto(
		@Schema(example = "3") Long id,
		@Schema(example = "ayse") String username,
		@Schema(example = "ONAYLAYICI") Role role,
		@Schema(description = "false: pasif, giriş yapamaz") boolean enabled,
		@Schema(description = "Hatalı denemeler yüzünden bu ana kadar kilitli; kilitli değilse null") Instant lockedUntil,
		@Schema(description = "Son giriş; hiç girmediyse null") Instant lastLoginAt,
		Instant createdAt) {
}
