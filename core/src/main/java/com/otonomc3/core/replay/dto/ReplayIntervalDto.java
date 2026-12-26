package com.otonomc3.core.replay.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

/** A time interval, both ends included, within the replay's window. */
public record ReplayIntervalDto(
		@Schema(description = "Başlangıç") Instant from,
		@Schema(description = "Bitiş") Instant to) {
}
