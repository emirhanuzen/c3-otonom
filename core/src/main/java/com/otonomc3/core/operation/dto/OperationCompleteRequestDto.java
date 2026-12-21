package com.otonomc3.core.operation.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** Optional body of POST /api/operations/{id}/complete. */
@Schema(description = "Tamamlama seçenekleri")
public record OperationCompleteRequestDto(
		@Schema(description = "true: havadaki İHA'lara RTL gönderilir. Verilmezse komut gönderilmez.", example = "true")
		Boolean returnHome) {
}
