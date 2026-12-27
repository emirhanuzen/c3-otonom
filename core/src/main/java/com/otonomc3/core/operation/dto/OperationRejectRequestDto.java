package com.otonomc3.core.operation.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Body of reject. Who rejects is the logged in user; a "by" of an older client is ignored. */
@Schema(description = "Red sebebi")
public record OperationRejectRequestDto(
		@Schema(description = "Red sebebi (en fazla 500 karakter)", example = "IHA-2'nin görevi eksik")
		@NotBlank(message = "Red sebebi (reason) boş olamaz")
		@Size(max = 500, message = "Red sebebi en fazla {max} karakter olabilir")
		String reason) {
}
