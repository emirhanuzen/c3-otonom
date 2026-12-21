package com.otonomc3.core.operation.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

/** One drone of an operation. */
@Schema(description = "Operasyondaki İHA")
public record OperationDroneDto(
		@Schema(description = "İHA'nın kimliği", example = "1") Integer droneId,
		@Schema(description = "Operasyonda uçacağı görev; yedek İHA'da null", example = "3") Long missionId,
		@Schema(description = "Operasyona eklendiği an") Instant joinedAt) {
}
