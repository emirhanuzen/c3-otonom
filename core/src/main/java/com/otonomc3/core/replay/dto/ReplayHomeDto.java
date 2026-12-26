package com.otonomc3.core.replay.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

/** The autopilot's home from the given moment on (until the drone's next home). */
public record ReplayHomeDto(
		@Schema(description = "İHA'nın kimliği", example = "2") int droneId,
		@Schema(description = "Bu home'un telemetride ilk göründüğü an") Instant at,
		Double lat,
		Double lon,
		@Schema(description = "Deniz seviyesinden yükseklik, m") Double altMsl) {
}
