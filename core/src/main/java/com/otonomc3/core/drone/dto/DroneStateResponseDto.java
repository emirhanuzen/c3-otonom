package com.otonomc3.core.drone.dto;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.otonomc3.core.command.dto.CommandAvailabilityDto;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.drone.service.FlightPhase;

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
 * @param missionPhase APPROACH, ACTIVE, COMPLETED or STOPPED (MissionProgress.Phase); null without an
 *                     assigned mission. Added later; clients ignoring it are unaffected
 * @param missionToFirstM metres to the mission's first waypoint while the phase is APPROACH; null otherwise
 * @param flightPhase  the one flight phase (FlightPhaseResolver)
 * @param availableCommands every command type with whether it can be given now and why not (CommandRules);
 *                          the card draws its buttons from it alone
 * @param statusText   the card's status line in Turkish, e.g. "Görevde · Şafak Operasyonu"
 * @param primaryCommand the card's main button: TAKEOFF on the ground, LOITER on a mission in the air,
 *                       RESUME_MISSION otherwise in the air; null in the other phases
 * @param missionName  the assigned mission's name; null without one
 * @param missionOutdated the assigned mission was edited after its upload: the drone flies an old version
 *
 * The last seven were added later; clients ignoring them are unaffected.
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
		Double missionDeviation,
		@Schema(description = "Görevdeki aşama: APPROACH (1. noktaya gidiyor, ilerleme 1. noktada başlar), "
				+ "ACTIVE (görevi uçuyor), COMPLETED (tamamlandı), STOPPED (tamamlanmadan durduruldu: AUTO dışı "
				+ "mod ya da görev İHA'da değil); atanmış görev yoksa null", example = "APPROACH")
		MissionProgress.Phase missionPhase,
		@Schema(description = "Aşama APPROACH iken görevin 1. noktasına uzaklık (m); diğer aşamalarda null",
				example = "2400")
		Double missionToFirstM,
		@Schema(description = "Uçuş aşaması: GROUND_SAFE (motorlar kapalı), GROUND_ARMED (yerde, motorlar açık), "
				+ "TAKING_OFF, AIRBORNE, LANDING, UNKNOWN", example = "AIRBORNE")
		FlightPhase flightPhase,
		@Schema(description = "Her komut tipi için şu an verilebilir mi ve değilse Türkçe sebebi; arayüz butonları "
				+ "yalnız bu alandan çizilir")
		Map<CommandType, CommandAvailabilityDto> availableCommands,
		@Schema(description = "Kartın durum satırı", example = "Görevde · Şafak Operasyonu")
		String statusText,
		@Schema(description = "Kartın birincil butonu; uygun olmayan aşamada null", example = "LOITER")
		CommandType primaryCommand,
		@Schema(description = "Atanmış görevin adı; görev yoksa null", example = "Şafak Operasyonu")
		String missionName,
		@Schema(description = "Görev, İHA'ya yüklendikten sonra düzenlendi: İHA eski sürümü uçuyor", example = "false")
		boolean missionOutdated) {

	/** What the core works out for the card besides the telemetry (DroneStateAssembler). */
	public record View(FlightPhase flightPhase, Map<CommandType, CommandAvailabilityDto> availableCommands,
			String statusText, CommandType primaryCommand, String missionName, boolean missionOutdated) {

		public static final View NONE = new View(null, null, null, null, null, false);
	}

	/** Without a mission progress. */
	public static DroneStateResponseDto from(DroneLiveState state) {
		return from(state, null);
	}

	/** @param progress null without an assigned mission */
	public static DroneStateResponseDto from(DroneLiveState state, MissionProgress progress) {
		return from(state, progress, View.NONE);
	}

	/** @param progress null without an assigned mission */
	public static DroneStateResponseDto from(DroneLiveState state, MissionProgress progress, View view) {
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
				progress == null ? null : progress.deviationM(),
				progress == null ? null : progress.phase(),
				progress == null ? null : progress.toFirstM(),
				view.flightPhase(),
				view.availableCommands(),
				view.statusText(),
				view.primaryCommand(),
				view.missionName(),
				view.missionOutdated());
	}

}
