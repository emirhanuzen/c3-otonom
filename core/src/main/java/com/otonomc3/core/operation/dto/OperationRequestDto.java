package com.otonomc3.core.operation.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Body of POST/PUT /api/operations. The messages are the detail of the 400 answer (ApiExceptionHandler).
 *
 * @param objective null or blank: none
 */
@Schema(description = "Operasyon: ad ve amaç")
public record OperationRequestDto(
		@Schema(description = "Operasyonun adı (en fazla 100 karakter)", example = "Şafak")
		@NotBlank(message = "Operasyon adı boş olamaz")
		@Size(max = NAME_MAX_LENGTH, message = "Operasyon adı en fazla {max} karakter olabilir")
		String name,
		@Schema(description = "Kısa amaç açıklaması (en fazla 500 karakter); verilmeyebilir",
				example = "Kuzey hattının gözetlenmesi")
		@Size(max = OBJECTIVE_MAX_LENGTH, message = "Operasyon amacı en fazla {max} karakter olabilir")
		String objective) {

	public static final int NAME_MAX_LENGTH = 100;
	public static final int OBJECTIVE_MAX_LENGTH = 500;

}
