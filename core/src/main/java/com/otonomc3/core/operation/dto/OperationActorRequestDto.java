package com.otonomc3.core.operation.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Body of submit and approve. The name stands for the signed in user until there is RBAC; then the server takes it
 * from the session and checks the role instead.
 */
@Schema(description = "İşlemi yapan")
public record OperationActorRequestDto(
		@Schema(description = "Adı (en fazla 100 karakter)", example = "Ayşe Yılmaz")
		@NotBlank(message = "Ad (by) boş olamaz")
		@Size(max = 100, message = "Ad en fazla {max} karakter olabilir")
		String by) {
}
