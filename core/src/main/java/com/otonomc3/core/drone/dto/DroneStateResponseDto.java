package com.otonomc3.core.drone.dto;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.otonomc3.core.bingo.dto.ReturnBatteryDto;
import com.otonomc3.core.command.dto.CommandAvailabilityDto;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.drone.service.FlightPhase;

import com.otonomc3.core.drone.service.LinkStatus;
import com.otonomc3.core.mission.service.MissionProgress;
import com.otonomc3.core.spoofing.dto.GpsSpoofingDto;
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
 * @param returnBattery the battery a drone in the air needs to fly home and land (ReturnBatteryEstimator);
 *                      null on the ground, while landing, or when its position or home is unknown
 * @param simFaults the fault injections in effect on a SITL aircraft (TelemetryMessageDto.SimFaults); only while
 *                  the sim profile is on (otonom.sim.enabled), else null
 * @param gpsSpoofing the GPS spoofing symptoms that count now (GpsSpoofingDetector); null while there is none
 *
 * The last ten were added later; clients ignoring them are unaffected.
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
		boolean missionOutdated,
		@Schema(description = "Havadaki İHA'nın eve dönüp inmesi için gereken batarya (bingo tahmini); yerde, "
				+ "iniyorken ya da konum/ev bilinmiyorsa null. Sonradan eklendi")
		ReturnBatteryDto returnBattery,
		@Schema(description = "Yalnız simülasyon profilinde: İHA'da açık arıza enjeksiyonları (SITL parametrelerinden "
				+ "okunur; FAULT_RESET'e kadar, SITL yeniden başlasa bile açık kalır). Simülasyon kapalıysa, "
				+ "adaptör hiçbirini okuyamadıysa ya da eski adaptörde null. Sonradan eklendi")
		TelemetryMessageDto.SimFaults simFaults,
		@Schema(description = "GPS sahteciliği belirtileri (seviye, başlık, değerleriyle belirtiler); belirti yokken null. "
				+ "Sonradan eklendi")
		GpsSpoofingDto gpsSpoofing) {

	/** Without the GPS spoofing symptoms (none). */
	public DroneStateResponseDto(Integer droneId, LinkStatus linkStatus, Instant lastSeenAt, long ageMs,
			UUID sessionId, Long seq, Instant timestamp, TelemetryMessageDto.Position position,
			TelemetryMessageDto.Velocity velocity, TelemetryMessageDto.Battery battery, TelemetryMessageDto.Gps gps,
			TelemetryMessageDto.Status status, TelemetryMessageDto.Home home, TelemetryMessageDto.Attitude attitude,
			Double missionProgress, Integer missionLap, TelemetryMessageDto.Terrain terrain,
			TelemetryMessageDto.Navigation navigation, Double missionDeviation, MissionProgress.Phase missionPhase,
			Double missionToFirstM, FlightPhase flightPhase, Map<CommandType, CommandAvailabilityDto> availableCommands,
			String statusText, CommandType primaryCommand, String missionName, boolean missionOutdated,
			ReturnBatteryDto returnBattery, TelemetryMessageDto.SimFaults simFaults) {
		this(droneId, linkStatus, lastSeenAt, ageMs, sessionId, seq, timestamp, position, velocity, battery, gps,
				status, home, attitude, missionProgress, missionLap, terrain, navigation, missionDeviation,
				missionPhase, missionToFirstM, flightPhase, availableCommands, statusText, primaryCommand, missionName,
				missionOutdated, returnBattery, simFaults, null);
	}

	/** Without the simulator faults (none). */
	public DroneStateResponseDto(Integer droneId, LinkStatus linkStatus, Instant lastSeenAt, long ageMs,
			UUID sessionId, Long seq, Instant timestamp, TelemetryMessageDto.Position position,
			TelemetryMessageDto.Velocity velocity, TelemetryMessageDto.Battery battery, TelemetryMessageDto.Gps gps,
			TelemetryMessageDto.Status status, TelemetryMessageDto.Home home, TelemetryMessageDto.Attitude attitude,
			Double missionProgress, Integer missionLap, TelemetryMessageDto.Terrain terrain,
			TelemetryMessageDto.Navigation navigation, Double missionDeviation, MissionProgress.Phase missionPhase,
			Double missionToFirstM, FlightPhase flightPhase, Map<CommandType, CommandAvailabilityDto> availableCommands,
			String statusText, CommandType primaryCommand, String missionName, boolean missionOutdated,
			ReturnBatteryDto returnBattery) {
		this(droneId, linkStatus, lastSeenAt, ageMs, sessionId, seq, timestamp, position, velocity, battery, gps,
				status, home, attitude, missionProgress, missionLap, terrain, navigation, missionDeviation,
				missionPhase, missionToFirstM, flightPhase, availableCommands, statusText, primaryCommand, missionName,
				missionOutdated, returnBattery, null, null);
	}

	/**
	 * What the core works out for the card besides the telemetry (DroneStateAssembler); DroneMapper copies it in.
	 *
	 * @param simFaults the telemetry's simFaults while the sim profile is on, else null
	 * @param gpsSpoofing the GPS spoofing symptoms that count now, null while there is none
	 */
	public record View(FlightPhase flightPhase, Map<CommandType, CommandAvailabilityDto> availableCommands,
			String statusText, CommandType primaryCommand, String missionName, boolean missionOutdated,
			ReturnBatteryDto returnBattery, TelemetryMessageDto.SimFaults simFaults, GpsSpoofingDto gpsSpoofing) {

		/** Without the GPS spoofing symptoms. */
		public View(FlightPhase flightPhase, Map<CommandType, CommandAvailabilityDto> availableCommands,
				String statusText, CommandType primaryCommand, String missionName, boolean missionOutdated,
				ReturnBatteryDto returnBattery, TelemetryMessageDto.SimFaults simFaults) {
			this(flightPhase, availableCommands, statusText, primaryCommand, missionName, missionOutdated,
					returnBattery, simFaults, null);
		}

		/** Without the simulator faults. */
		public View(FlightPhase flightPhase, Map<CommandType, CommandAvailabilityDto> availableCommands,
				String statusText, CommandType primaryCommand, String missionName, boolean missionOutdated,
				ReturnBatteryDto returnBattery) {
			this(flightPhase, availableCommands, statusText, primaryCommand, missionName, missionOutdated,
					returnBattery, null);
		}

		/** Without the return battery (unknown). */
		public View(FlightPhase flightPhase, Map<CommandType, CommandAvailabilityDto> availableCommands,
				String statusText, CommandType primaryCommand, String missionName, boolean missionOutdated) {
			this(flightPhase, availableCommands, statusText, primaryCommand, missionName, missionOutdated, null);
		}

	}

}
