package com.otonomc3.core.command.service;

import com.otonomc3.core.drone.service.FlightPhase;

/**
 * The drone's flight phase does not allow the command (CommandRules), in a case that is neither
 * "on the ground" (DroneOnGroundException) nor "in flight" (DroneInFlightException): taking off,
 * landing, or a flight phase that is not known (FlightPhase.UNKNOWN). The message is the table's reason, shown to the operator as is.
 */
public class CommandNotAllowedException extends RuntimeException {

	private final int droneId;
	private final CommandType type;
	private final FlightPhase phase;

	public CommandNotAllowedException(int droneId, CommandType type, FlightPhase phase, String reason) {
		super(reason);
		this.droneId = droneId;
		this.type = type;
		this.phase = phase;
	}

	public int getDroneId() {
		return droneId;
	}

	public CommandType getType() {
		return type;
	}

	public FlightPhase getPhase() {
		return phase;
	}

}
