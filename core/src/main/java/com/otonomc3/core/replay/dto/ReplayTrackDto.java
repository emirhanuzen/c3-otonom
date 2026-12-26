package com.otonomc3.core.replay.dto;

import java.time.Instant;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/** The sampled tracks of an operation's drones (GET /api/operations/{id}/replay/track). */
public record ReplayTrackDto(
		@Schema(description = "Yanıtın başlangıcı (dahil); örneklerin t'si buradan itibaren ms") Instant from,
		@Schema(description = "Yanıtın sonu (hariç)") Instant to,
		@Schema(description = "Örnekleme hızı, Hz", example = "2") double hz,
		@Schema(description = "Mod adları; örneklerin mode değeri bu listedeki sıradır", example = "[\"AUTO\", \"RTL\"]")
		List<String> modes,
		@Schema(description = "İHA başına sütunlu örnekler; aralıkta örneği olmayan İHA listede yok")
		List<ReplayDroneTrackDto> drones) {
}
