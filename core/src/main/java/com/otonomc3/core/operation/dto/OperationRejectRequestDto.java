package com.otonomc3.core.operation.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Body of reject; see {@link OperationActorRequestDto} about the name. */
@Schema(description = "Red: kim ve neden")
public record OperationRejectRequestDto(
		@Schema(description = "Reddedenin adı", example = "Ayşe Yılmaz")
		@NotBlank(message = "Ad (by) boş olamaz")
		@Size(max = 100, message = "Ad en fazla {max} karakter olabilir")
		String by,
		@Schema(description = "Red sebebi (en fazla 500 karakter)", example = "IHA-2'nin görevi eksik")
		@NotBlank(message = "Red sebebi (reason) boş olamaz")
		@Size(max = 500, message = "Red sebebi en fazla {max} karakter olabilir")
		String reason) {
}
