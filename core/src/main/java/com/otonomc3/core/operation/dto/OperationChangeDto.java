package com.otonomc3.core.operation.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/** The answer to a transition or to adding a drone. */
@Schema(description = "Operasyonun yeni hali ve değişikliğin her İHA için sonucu")
public record OperationChangeDto(
		@Schema(description = "Operasyon, değişiklikten sonra") OperationDto operation,
		@Schema(description = "İHA'ya göre sıralı sonuçlar") List<OperationDroneResultDto> results) {
}
