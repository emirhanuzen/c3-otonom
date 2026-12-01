package com.otonomc3.core.drone.dto;

import java.time.Instant;
import java.util.UUID;

import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.mission.service.MissionProgress;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Live state of one drone as returned by the REST API.
 *
 * @param lastSeenAt when the newest message was received
 * @param ageMs      milliseconds since lastSeenAt
 * @param timestamp  the newest message's own timestamp, set by the edge adapter
 * @param attitude   roll and pitch (degrees); null when the adapter does not send them
 * @param missionProgress how far along its assigned mission the drone is by distance, 0..1; null without one
 * @param missionLap the lap of an assigned looped mission (1 = first); null otherwise
 * @param terrain    the ground under the drone (agl, terrainHeight, terrainStatus); null from older adapters
 * @param navigation the autopilot's cross-track error and distance to the waypoint; null from older adapters
 * @param missionDeviation metres from the leg of the assigned mission the drone flies; null otherwise
 */
public record DroneStateResponseDto(
		Integer droneId,
		LinkStatus linkStatus,
		Instant lastSeenAt,
		long ageMs,
		UUID sessionId,
		Long seq,
		Instant timestamp,
		TelemetryMessageDto.Position position,
		TelemetryMessageDto.Velocity velocity,
		TelemetryMessageDto.Battery battery,
		TelemetryMessageDto.Gps gps,
		TelemetryMessageDto.Status status,
		TelemetryMessageDto.Home home,
		TelemetryMessageDto.Attitude attitude,
		@Schema(description = "Atanmış görevde mesafeye göre ilerleme (0..1): tamamlanan bacaklar ve mevcut "
				+ "bacakta katedilen kısım, bölü görevin toplam uzunluğu. Atanmış görev yoksa null", example = "0.37")
		Double missionProgress,
		@Schema(description = "Döngülü görevde uçulan tur (1 = ilk tur); döngüsüz görevde ya da görev yoksa null",
				example = "2")
		Integer missionLap,
		TelemetryMessageDto.Terrain terrain,
		TelemetryMessageDto.Navigation navigation,
		@Schema(description = "İHA'nın atanmış görevde uçtuğu bacağın planlanan çizgisine uzaklığı (m); "
				+ "görev, konum ya da uçulan bacak yoksa null", example = "12")
		Double missionDeviation) {

	/** Without a mission progress. */
	public static DroneStateResponseDto from(DroneLiveState state) {
		return from(state, null);
	}

	/** @param progress null without an assigned mission */
	public static DroneStateResponseDto from(DroneLiveState state, MissionProgress progress) {
		TelemetryMessageDto message = state.message();
		return new DroneStateResponseDto(
				message.droneId(),
				state.linkStatus(),
				state.lastSeenAt(),
				state.age().toMillis(),
				message.sessionId(),
				message.seq(),
				message.timestamp(),
				message.position(),
				message.velocity(),
				message.battery(),
				message.gps(),
				message.status(),
				message.home(),
				message.attitude(),
				progress == null ? null : progress.fraction(),
				progress == null ? null : progress.lap(),
				message.terrain(),
				message.navigation(),
				progress == null ? null : progress.deviationM());
	}

}
