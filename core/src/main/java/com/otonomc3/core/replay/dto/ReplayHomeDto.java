package com.otonomc3.core.replay.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

/** The autopilot's home and RTL altitude from the given moment on (until the drone's next entry). */
public record ReplayHomeDto(
		@Schema(description = "İHA'nın kimliği", example = "2") int droneId,
		@Schema(description = "Bu home'un (ya da RTL irtifasının) telemetride ilk göründüğü an") Instant at,
		Double lat,
		Double lon,
		@Schema(description = "Deniz seviyesinden yükseklik, m") Double altMsl,
		@Schema(description = "RTL irtifası, m (home'a göre); bilinmiyorsa null", example = "130") Double rtlAltitudeM) {
}
