package com.otonomc3.core.alarm.rule;

/** What an alarm is about. A drone has at most one active alarm of each type. */
public enum AlarmType {

	/** The drone's link is STALE or LOST. */
	LINK,

	/** Battery percentage is below the warning or critical threshold. */
	LOW_BATTERY,

	/** GPS fix type or satellite count is too low. */
	GPS_DEGRADED,

	/** An armed drone in an autonomous mode flies below the minimum relative altitude. */
	LOW_ALTITUDE,

	/** The drone is inside an active no-fly zone. */
	GEOFENCE_VIOLATION,

	/** The drone is outside every active no-fly zone, but its current track enters one within the lookahead. */
	GEOFENCE_PREDICTED,

	/** The autopilot reports a breach of its onboard fence (telemetry status.fenceBreached); its fence action runs. */
	FENCE_BREACH,

	/** An airborne drone is closer to the ground under it (telemetry terrain.agl) than the terrain clearance. */
	TERRAIN_CLEARANCE,

	/** In AUTO, the drone has been off its line to the current waypoint (navigation.xtrackError) for a while. */
	ROUTE_DEVIATION,

	/**
	 * An airborne drone's battery is near (WARNING) or at (CRITICAL) what it needs to fly home and land
	 * (BingoRule); a CRITICAL one gets RTL once (BingoReturn).
	 */
	BINGO,

	/**
	 * An airborne drone needs clearly more battery to fly home and land than it has (HomeUnreachableRule,
	 * otonom.bingo.unreachable-margin-percent); always CRITICAL. Nothing is sent: choosing where to put it down
	 * is the operator's call (alternate landing sites are not there yet).
	 */
	HOME_UNREACHABLE,

	/**
	 * Two airborne drones are predicted to come within each other's protection cylinder within the lookahead
	 * (CollisionRiskRule, otonom.conflict.*); WARNING or CRITICAL. One alarm per pair: droneId is the smaller id,
	 * peerDroneId the larger. Only a warning: nothing is sent (docs/design/carpisma-uyarisi.md, decision 1).
	 */
	COLLISION_RISK,

	/**
	 * An airborne drone's GPS contradicts its other sources (GpsSpoofingRule, otonom.gps-spoofing.*,
	 * docs/design/gps-sahteciligi.md): WARNING with one symptom ("GPS sahteciliği şüphesi"), CRITICAL with at least
	 * two ("GPS sahteciliği olası"). Only a warning: nothing is sent.
	 */
	GPS_SPOOFING

}
