package com.otonomc3.core.mission.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Something about a mission that does not block it but the operator should know, for now a sharp turn.
 *
 * @param index   the waypoint it is about (0 = first)
 * @param turnDeg how much the mission turns there, 0 (straight on) to 180 (back the same way)
 */
@Schema(description = "Görevi engellemeyen uyarı (şimdilik keskin dönüş)")
public record MissionWarningDto(
		@Schema(description = "Uyarının noktası (0 = ilk nokta)", example = "2") int index,
		@Schema(description = "Noktadaki dönüş açısı, derece (0 düz, 180 geri dönüş)", example = "150") double turnDeg,
		@Schema(description = "Operatöre gösterilen metin", example = "3. noktada keskin dönüş (150°): sapma beklenir")
		String message) {
}
