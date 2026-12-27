package com.otonomc3.core.operation.dto;

import java.time.Instant;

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
		String objective,
		@Schema(description = "Planlanan başlangıç zamanı; verilmeyebilir", example = "2026-12-28T06:00:00Z")
		Instant plannedStartAt,
		@Schema(description = "Kontroller geçerse kendisi başlasın; planlanan başlangıç gerektirir") Boolean autoStart) {

	public static final int NAME_MAX_LENGTH = 100;
	public static final int OBJECTIVE_MAX_LENGTH = 500;

	/** Without a schedule. */
	public OperationRequestDto(String name, String objective) {
		this(name, objective, null, null);
	}

}
