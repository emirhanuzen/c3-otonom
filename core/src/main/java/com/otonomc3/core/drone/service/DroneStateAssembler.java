package com.otonomc3.core.drone.service;

import java.util.Map;
import java.util.Set;

import com.otonomc3.core.bingo.dto.ReturnBatteryDto;
import com.otonomc3.core.bingo.service.ReturnBatteryEstimator;
import com.otonomc3.core.command.dto.CommandAvailabilityDto;
import com.otonomc3.core.command.service.CommandRules;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.config.SimProperties;
import com.otonomc3.core.drone.dto.DroneStateResponseDto;
import com.otonomc3.core.drone.mapper.DroneMapper;
import com.otonomc3.core.mission.service.MissionProgress;
import com.otonomc3.core.mission.service.MissionProgressService;
import com.otonomc3.core.spoofing.dto.GpsSpoofingDto;
import com.otonomc3.core.spoofing.service.GpsSpoofingDetector;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.springframework.stereotype.Component;

/**
 * Builds the live state of a drone for the REST API and /topic/drones: the telemetry, the mission
 * progress, the flight phase (FlightPhaseResolver), the commands it can take (CommandRules), the
 * card's status line and its main button, and in the air the battery needed to fly home
 * (ReturnBatteryEstimator), the GPS spoofing symptoms that count now (GpsSpoofingDetector), and in the sim profile only the simulator faults in effect (the telemetry's
 * simFaults). The interface draws from these alone and works out none of them itself.
 */
@Component
public class DroneStateAssembler {

	public static final String UNKNOWN_TEXT = "Durum bilinmiyor";
	public static final String GROUND_SAFE_TEXT = "Yerde, motorlar kapalı";
	public static final String GROUND_ARMED_TEXT = "Yerde, motorlar açık";
	public static final String TAKING_OFF_TEXT = "Kalkıyor";
	public static final String LANDING_TEXT = "İniyor";
	public static final String ON_MISSION_TEXT = "Görevde · ";
	public static final String RTL_TEXT = "Eve dönüyor";
	public static final String LOITER_TEXT = "Bekliyor";
	public static final String GUIDED_TEXT = "Noktaya gidiyor";
	public static final String AUTO_TEXT = "Rotada";
	public static final String AIRBORNE_TEXT = "Havada";

	/** Mission phases in which the drone flies its assigned mission. */
	private static final Set<MissionProgress.Phase> FLYING_MISSION = Set.of(MissionProgress.Phase.APPROACH,
			MissionProgress.Phase.ACTIVE);

	private final FlightPhaseResolver phaseResolver;
	private final MissionProgressService missionProgress;
	private final SimProperties simProperties;
	private final DroneMapper mapper;
	private final ReturnBatteryEstimator returnEstimator;
	private final GpsSpoofingDetector spoofingDetector;

	public DroneStateAssembler(FlightPhaseResolver phaseResolver, MissionProgressService missionProgress,
			SimProperties simProperties, DroneMapper mapper, ReturnBatteryEstimator returnEstimator,
			GpsSpoofingDetector spoofingDetector) {
		this.phaseResolver = phaseResolver;
		this.missionProgress = missionProgress;
		this.simProperties = simProperties;
		this.mapper = mapper;
		this.returnEstimator = returnEstimator;
		this.spoofingDetector = spoofingDetector;
	}

	public DroneStateResponseDto assemble(DroneLiveState state) {
		TelemetryMessageDto message = state.message();
		MissionProgress progress = missionProgress.progress(message).orElse(null);
		MissionProgressService.AssignedMission mission = message.droneId() == null ? null
				: missionProgress.assigned(message.droneId()).orElse(null);
		FlightPhase phase = phaseResolver.resolve(state);
		Map<CommandType, CommandAvailabilityDto> available = CommandRules.availability(phase, state.linkStatus(),
				message, simProperties.enabled());
		String mode = message.status() == null ? null : message.status().mode();
		boolean onMission = mission != null && progress != null && FLYING_MISSION.contains(progress.phase());
		return mapper.toDto(state, progress, new DroneStateResponseDto.View(phase, available,
				statusText(phase, mode, onMission ? mission.name() : null), primaryCommand(phase, onMission),
				mission == null ? null : mission.name(), mission != null && mission.outdated(),
				returnBattery(state, phase), simProperties.enabled() ? message.simFaults() : null,
				message.droneId() == null ? null
						: spoofingDetector.current(message.droneId()).map(GpsSpoofingDto::of).orElse(null)));
	}

	/** Only in the air (AIRBORNE, TAKING_OFF): on the ground and while landing there is no way home to fly. */
	private ReturnBatteryDto returnBattery(DroneLiveState state, FlightPhase phase) {
		if (phase != FlightPhase.AIRBORNE && phase != FlightPhase.TAKING_OFF) {
			return null;
		}
		return returnEstimator.estimate(state).map(ReturnBatteryDto::of).orElse(null);
	}

	/**
	 * The card's status line.
	 *
	 * @param missionName the assigned mission's name while the drone flies it, else null
	 */
	public static String statusText(FlightPhase phase, String mode, String missionName) {
		return switch (phase) {
			case GROUND_SAFE -> GROUND_SAFE_TEXT;
			case GROUND_ARMED -> GROUND_ARMED_TEXT;
			case TAKING_OFF -> TAKING_OFF_TEXT;
			case LANDING -> LANDING_TEXT;
			case UNKNOWN -> UNKNOWN_TEXT;
			case AIRBORNE -> {
				if (missionName != null) {
					yield ON_MISSION_TEXT + missionName;
				}
				yield switch (mode == null ? "" : mode) {
					case "RTL" -> RTL_TEXT;
					case "LOITER" -> LOITER_TEXT;
					case "GUIDED" -> GUIDED_TEXT;
					case "AUTO" -> AUTO_TEXT;
					case "" -> AIRBORNE_TEXT;
					default -> AIRBORNE_TEXT + " · " + mode;
				};
			}
		};
	}

	/** On the ground: TAKEOFF; in the air on its mission: LOITER; in the air otherwise: RESUME_MISSION. */
	public static CommandType primaryCommand(FlightPhase phase, boolean onMission) {
		if (phase.onGround()) {
			return CommandType.TAKEOFF;
		}
		if (phase == FlightPhase.AIRBORNE) {
			return onMission ? CommandType.LOITER : CommandType.RESUME_MISSION;
		}
		return null;
	}

}
