package com.otonomc3.core.operation.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * Body of POST /api/operations/{id}/drones. The messages are the detail of the 400 answer.
 *
 * @param missionId null: a spare, without a mission
 */
@Schema(description = "Operasyona eklenecek İHA")
public record OperationDroneRequestDto(
		@Schema(description = "İHA'nın kimliği", example = "1")
		@NotNull(message = "İHA kimliği (droneId) verilmeli")
		@Positive(message = "İHA kimliği (droneId) pozitif olmalı")
		Integer droneId,
		@Schema(description = "Uçacağı görev; verilmezse İHA yedek olarak eklenir", example = "3")
		Long missionId) {
}
