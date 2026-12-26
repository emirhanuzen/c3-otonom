package com.otonomc3.core.mission.dto;

import java.util.List;

import com.otonomc3.core.conflict.dto.CommandConflictDto;
import io.swagger.v3.oas.annotations.media.Schema;

/** How a mission relates to the effective no-fly zones, and the warnings that do not block it. */
@Schema(description = "Görevin yasak bölgelere göre doğrulaması")
public record MissionValidationDto(
		@Schema(description = "true: hiçbir bacak engelli değil ve hiçbir nokta bölge içinde değil "
				+ "(uyarılar engellemez)") boolean ok,
		@Schema(description = "Bacaklar: İHA verildiyse önce İHA'dan ilk noktaya, sonra sırayla noktalar arası, "
				+ "döngüde en sonda son noktadan ilk noktaya") List<MissionLegDto> legs,
		@Schema(description = "Yasak bölgenin (150 m payıyla) içindeki noktaların sıraları (0 = ilk nokta)")
		List<Integer> waypointsInZone,
		@Schema(description = "waypointsInZone'daki her nokta için onu içine alan bölgeler")
		List<MissionWaypointZoneDto> waypointZones,
		@Schema(description = "Engellemeyen uyarılar: otonom.mission.sharp-turn-deg'den keskin dönüşler")
		List<MissionWarningDto> warnings,
		@Schema(description = "Görev + dönüşün batarya menziline sığıp sığmadığı; engellemez (ok'u etkilemez). "
				+ "Sonradan eklendi; null olabilir") MissionRangeDto range,
		@Schema(description = "Komut öncesi çakışma uyarıları (İHA verildiyse; açık görevin son noktası havadaki başka "
				+ "bir İHA'nın hedefine/dairesine yakın); engellemez. Sonradan eklendi; boş olabilir")
		List<CommandConflictDto> conflicts) {

	/** Without the conflict check. */
	public MissionValidationDto(boolean ok, List<MissionLegDto> legs, List<Integer> waypointsInZone,
			List<MissionWaypointZoneDto> waypointZones, List<MissionWarningDto> warnings, MissionRangeDto range) {
		this(ok, legs, waypointsInZone, waypointZones, warnings, range, List.of());
	}

	public MissionValidationDto withConflicts(List<CommandConflictDto> found) {
		return new MissionValidationDto(ok, legs, waypointsInZone, waypointZones, warnings, range, List.copyOf(found));
	}

	/** Without the zones of the waypoints and the warnings. */
	public MissionValidationDto(boolean ok, List<MissionLegDto> legs, List<Integer> waypointsInZone) {
		this(ok, legs, waypointsInZone, List.of(), List.of(), null);
	}

	/** Without the warnings. */
	public MissionValidationDto(boolean ok, List<MissionLegDto> legs, List<Integer> waypointsInZone,
			List<MissionWaypointZoneDto> waypointZones) {
		this(ok, legs, waypointsInZone, waypointZones, List.of(), null);
	}

	/** Without the range check. */
	public MissionValidationDto(boolean ok, List<MissionLegDto> legs, List<Integer> waypointsInZone,
			List<MissionWaypointZoneDto> waypointZones, List<MissionWarningDto> warnings) {
		this(ok, legs, waypointsInZone, waypointZones, warnings, null);
	}

}
