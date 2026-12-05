package com.otonomc3.core.mission.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The mission assigned to one drone. missionVersion and outdated were added later (V8); clients
 * ignoring them are unaffected.
 */
@Schema(description = "İHA'ya atanmış görev")
public record MissionAssignmentDto(
		@Schema(example = "1") int droneId,
		@Schema(example = "3") long missionId,
		@Schema(example = "Artı") String missionName,
		@Schema(description = "Görevin nokta sayısı", example = "12") int waypointCount,
		boolean loop,
		Instant assignedAt,
		@Schema(description = "İHA'nın bu görevde en son bildirdiği öğe (1 = ilk nokta); henüz yoksa null",
				example = "3") Integer lastSeq,
		@Schema(description = "İHA'ya yüklenen görev sürümü (yükleme anındaki görev updatedAt'i); bilinmiyorsa null")
		Instant missionVersion,
		@Schema(description = "Görev, İHA'ya yüklendikten sonra düzenlendi: İHA eski sürümü uçuyor", example = "false")
		boolean outdated) {

	/** True when the uploaded version is known and is not the mission's current one. */
	public static boolean outdated(Instant missionVersion, Instant missionUpdatedAt) {
		return missionVersion != null && missionUpdatedAt != null && !missionVersion.equals(missionUpdatedAt);
	}

}
