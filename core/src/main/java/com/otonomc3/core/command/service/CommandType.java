package com.otonomc3.core.command.service;

/**
 * Command types of docs/contracts/command-v1.md. Which one a drone can take in which flight phase is
 * the table of CommandRules.
 */
public enum CommandType {

	/** Allowed on the ground too: it is the way home in any situation. */
	RTL(false),

	/**
	 * Flight mode AUTO. When the drone has an assigned mission that is not the one on board (a
	 * ROUTE or GOTO came after it), the core sends that mission again as a MISSION_UPLOAD instead,
	 * from the item the drone last reported (see DroneMissionService).
	 */
	RESUME_MISSION(false),

	/** Flight mode LOITER. */
	LOITER(false),

	/**
	 * Params: lat, lon, alt (metres above home). Planned around the no-fly zones right before it
	 * is sent: when the straight line crosses one, a ROUTE is sent instead (see CommandService).
	 */
	GOTO(false),

	/**
	 * Params: waypoints ([[lat, lon, alt], ...], the last one is the target). Uploaded as the
	 * drone's mission and flown in AUTO; replaces the mission that was on the drone.
	 */
	ROUTE(false),

	/**
	 * Params: waypoints ([[lat, lon, alt], ...]), loop (true: DO_JUMP back to the first waypoint),
	 * startSeq (the mission item to fly first, 1 = first waypoint). Uploaded as the drone's mission
	 * and flown in AUTO from startSeq; sent by MissionService (assign) and for RESUME_MISSION.
	 */
	MISSION_UPLOAD(false),

	/**
	 * Params (computed by the core, LandingService): approach ([lat, lon, alt]) and land ([lat, lon],
	 * the home). Uploaded as the mission [home, DO_LAND_START, approach, NAV_LAND] and flown in AUTO;
	 * the autopilot disarms itself after the touchdown.
	 */
	LAND(false),

	/**
	 * Params: alt (metres above home, 30..300, default 60). Only allowed on the ground and
	 * outside the effective no-fly zones; see CommandService.
	 */
	TAKEOFF(false),

	/** Stops the motors (no force). Only allowed while the drone stands still on the ground. */
	DISARM(false),

	/**
	 * Params: version, action (RTL or REPORT), polygons ([[[lat, lon], ...], ...]). Replaces the
	 * autopilot's onboard exclusion fences; sent by FenceSyncService, on the ground and in flight.
	 */
	FENCE_UPLOAD(false),

	FAULT_BATTERY_DRAIN(true),

	/** Params: enabled (true = GPS lost). */
	FAULT_GPS_LOSS(true),

	/**
	 * Params: enabled (true = the simulated GPS is spoofed: drifts slowly with SIM_GPS1_GLTV, or on older firmware is
	 * offset at once with SIM_GPS1_GLTCH / SIM_GPS_GLITCH; false = back to the true position).
	 * docs/design/gps-sahteciligi.md, section 6.
	 */
	FAULT_GPS_SPOOF(true),

	FAULT_LOW_ALTITUDE(true),

	/** Params: seconds (1..60). */
	FAULT_LINK_DROP(true),

	FAULT_RESET(true),

	/*
	 * Each turns one fault off and leaves the others, and the battery charge, as they are; no params.
	 * Separate types rather than an "enabled" param, so an older adapter rejects them (unknown type)
	 * instead of turning the fault on.
	 */

	/** BATT_AMP_PERVLT back to SITL's 17; the battery is not refilled. */
	FAULT_BATTERY_DRAIN_OFF(true),

	/** The RTL altitude (RTL_ALTITUDE, or ALT_HOLD_RTL before ArduPlane 4.5) back to the drone's staggered one (100 m + 30 m x (droneId - 1) by default), without an RTL. */
	FAULT_LOW_ALTITUDE_OFF(true),

	/** Ends a FAULT_LINK_DROP early; also taken while the drone's link is not ONLINE (the drop makes it so). */
	FAULT_LINK_DROP_OFF(true),

	/** SIM_BATT_CAP_AH back to 0 (SITL's unlimited simulated pack). */
	FAULT_BATTERY_CAPACITY_OFF(true);

	private final boolean simFault;

	CommandType(boolean simFault) {
		this.simFault = simFault;
	}

	/** True for the FAULT_* types, which change SITL parameters and are only allowed with otonom.sim.enabled. */
	public boolean isSimFault() {
		return simFault;
	}

}
