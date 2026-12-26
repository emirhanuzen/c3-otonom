package com.otonomc3.core.drone.mapper;

import java.time.Duration;
import java.util.Map;

import com.otonomc3.core.command.dto.CommandAvailabilityDto;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.drone.dto.DroneStateResponseDto;
import com.otonomc3.core.drone.service.DroneLiveState;
import com.otonomc3.core.mission.service.MissionProgress;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;

/**
 * The live state of a drone, its mission progress and what DroneStateAssembler worked out for the card
 * (flight phase, available commands, status line...) as one DroneStateResponseDto. Only copies: every
 * computed value comes in through {@code view}.
 */
@Mapper
public interface DroneMapper {

	/**
	 * @param progress null without an assigned mission; all mission* fields are then null
	 * @param view     what the core works out for the card besides the telemetry
	 */
	@Mapping(target = "droneId", source = "state.message.droneId")
	@Mapping(target = "linkStatus", source = "state.linkStatus")
	@Mapping(target = "lastSeenAt", source = "state.lastSeenAt")
	@Mapping(target = "ageMs", source = "state.age", qualifiedByName = "toMillis")
	@Mapping(target = "sessionId", source = "state.message.sessionId")
	@Mapping(target = "seq", source = "state.message.seq")
	@Mapping(target = "timestamp", source = "state.message.timestamp")
	@Mapping(target = "position", source = "state.message.position")
	@Mapping(target = "velocity", source = "state.message.velocity")
	@Mapping(target = "battery", source = "state.message.battery")
	@Mapping(target = "gps", source = "state.message.gps")
	@Mapping(target = "status", source = "state.message.status")
	@Mapping(target = "home", source = "state.message.home")
	@Mapping(target = "attitude", source = "state.message.attitude")
	@Mapping(target = "terrain", source = "state.message.terrain")
	@Mapping(target = "navigation", source = "state.message.navigation")
	@Mapping(target = "missionProgress", source = "progress.fraction")
	@Mapping(target = "missionLap", source = "progress.lap")
	@Mapping(target = "missionDeviation", source = "progress.deviationM")
	@Mapping(target = "missionPhase", source = "progress.phase")
	@Mapping(target = "missionToFirstM", source = "progress.toFirstM")
	@Mapping(target = "flightPhase", source = "view.flightPhase")
	@Mapping(target = "availableCommands", source = "view.availableCommands", qualifiedByName = "sameMap")
	@Mapping(target = "statusText", source = "view.statusText")
	@Mapping(target = "primaryCommand", source = "view.primaryCommand")
	@Mapping(target = "missionName", source = "view.missionName")
	@Mapping(target = "missionOutdated", source = "view.missionOutdated")
	@Mapping(target = "returnBattery", source = "view.returnBattery")
	@Mapping(target = "simFaults", source = "view.simFaults")
	@Mapping(target = "gpsSpoofing", source = "view.gpsSpoofing")
	DroneStateResponseDto toDto(DroneLiveState state, MissionProgress progress, DroneStateResponseDto.View view);

	@Named("toMillis")
	default long toMillis(Duration age) {
		return age.toMillis();
	}

	/** The map CommandRules built (an EnumMap), passed on as it is rather than copied. */
	@Named("sameMap")
	default Map<CommandType, CommandAvailabilityDto> sameMap(Map<CommandType, CommandAvailabilityDto> map) {
		return map;
	}

}
