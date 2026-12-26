package com.otonomc3.core.replay.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

public record ReplayDroneDto(
		@Schema(description = "İHA'nın kimliği", example = "2") int droneId,
		@Schema(description = "İHA'nın operasyonda olduğu aralıklar, tekrarın penceresine kırpılmış; eskiden yeniye")
		List<ReplayIntervalDto> intervals) {
}
