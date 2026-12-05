package com.otonomc3.core.drone.service;

/**
 * Where a drone is in its flight, from its latest telemetry (FlightPhaseResolver). The one source of
 * "on the ground" and "in the air" for the command rules (CommandRules), the card and the mission launch.
 */
public enum FlightPhase {

	/** Disarmed. */
	GROUND_SAFE,

	/** Armed but not in the air (FlightPhaseResolver.isAirborne is false). */
	GROUND_ARMED,

	/** Armed in the autopilot's TAKEOFF mode. */
	TAKING_OFF,

	/** Armed and in the air. */
	AIRBORNE,

	/** Armed and landing: a landing mission (LAND command) flown in AUTO, or a landing mode. */
	LANDING,

	/** The armed state, or for an armed drone every altitude and speed, is unknown. */
	UNKNOWN;

	public boolean onGround() {
		return this == GROUND_SAFE || this == GROUND_ARMED;
	}

}
