package com.otonomc3.core.operation.service;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

import com.otonomc3.core.command.persistence.CommandEntity;
import com.otonomc3.core.command.persistence.CommandRepository;
import com.otonomc3.core.command.service.CommandStatus;
import com.otonomc3.core.command.service.CommandType;
import com.otonomc3.core.telemetry.dto.TelemetryMessageDto;
import org.springframework.stereotype.Component;

/**
 * Whether a drone is on its way home. An operation leaves such a drone alone: a LOITER or a
 * RESUME_MISSION would undo e.g. the automatic RTL of a critical battery, which is not sent again.
 */
@Component
class DroneReturnCheck {

	static final String RTL_MODE = "RTL";

	/** The commands that decide where a drone flies. */
	private static final Set<CommandType> MOVEMENT = EnumSet.of(CommandType.RTL, CommandType.LAND, CommandType.LOITER,
			CommandType.GOTO, CommandType.ROUTE, CommandType.MISSION_UPLOAD, CommandType.RESUME_MISSION,
			CommandType.TAKEOFF);
	private static final Set<CommandType> RETURN = EnumSet.of(CommandType.RTL, CommandType.LAND);
	private static final Set<CommandStatus> IN_EFFECT = EnumSet.of(CommandStatus.PENDING, CommandStatus.ACCEPTED);

	private final CommandRepository commands;

	DroneReturnCheck(CommandRepository commands) {
		this.commands = commands;
	}

	/**
	 * In mode RTL (also when the autopilot chose it), or its newest movement command is an RTL or LAND
	 * that is under way or accepted: the telemetry may not show it yet, and an RTL may end in a landing
	 * flown in AUTO.
	 */
	boolean isReturning(int droneId, TelemetryMessageDto message) {
		return inRtl(message) || newestMovement(droneId)
				.filter(command -> RETURN.contains(command.getType()) && IN_EFFECT.contains(command.getStatus()))
				.isPresent();
	}

	static boolean inRtl(TelemetryMessageDto message) {
		return message.status() != null && RTL_MODE.equals(message.status().mode());
	}

	Optional<CommandEntity> newestMovement(int droneId) {
		return commands.findFirstByDroneIdAndTypeInOrderByIssuedAtDescIdDesc(droneId, MOVEMENT);
	}

}
