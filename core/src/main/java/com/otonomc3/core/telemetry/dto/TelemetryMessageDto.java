package com.otonomc3.core.telemetry.dto;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * One telemetry snapshot as published by the edge adapter (schema.py), schema version 2.
 *
 * <p>Units are metres, m/s, degrees and volts. Any field may be null when the
 * value is unknown; unknown JSON fields are ignored so newer publishers can add fields.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TelemetryMessageDto(
		Integer schemaVersion,
		UUID sessionId,
		Integer droneId,
		Long seq,
		Instant timestamp,
		Position position,
		Velocity velocity,
		Battery battery,
		Gps gps,
		Status status,
		Home home,
		Attitude attitude,
		Terrain terrain,
		Navigation navigation,
		SimFaults simFaults) {

	public static final int SCHEMA_VERSION = 2;

	/** Without the home and the attitude (unknown). */
	public TelemetryMessageDto(Integer schemaVersion, UUID sessionId, Integer droneId, Long seq, Instant timestamp,
			Position position, Velocity velocity, Battery battery, Gps gps, Status status) {
		this(schemaVersion, sessionId, droneId, seq, timestamp, position, velocity, battery, gps, status, null, null,
				null, null, null);
	}

	/** Without the attitude (unknown; publishers before it was added). */
	public TelemetryMessageDto(Integer schemaVersion, UUID sessionId, Integer droneId, Long seq, Instant timestamp,
			Position position, Velocity velocity, Battery battery, Gps gps, Status status, Home home) {
		this(schemaVersion, sessionId, droneId, seq, timestamp, position, velocity, battery, gps, status, home, null,
				null, null, null);
	}

	/** Without the terrain and the navigation (publishers before they were added). */
	public TelemetryMessageDto(Integer schemaVersion, UUID sessionId, Integer droneId, Long seq, Instant timestamp,
			Position position, Velocity velocity, Battery battery, Gps gps, Status status, Home home,
			Attitude attitude) {
		this(schemaVersion, sessionId, droneId, seq, timestamp, position, velocity, battery, gps, status, home,
				attitude, null, null, null);
	}

	/** Without the simulator faults (publishers before they were added, and real aircraft). */
	public TelemetryMessageDto(Integer schemaVersion, UUID sessionId, Integer droneId, Long seq, Instant timestamp,
			Position position, Velocity velocity, Battery battery, Gps gps, Status status, Home home,
			Attitude attitude, Terrain terrain, Navigation navigation) {
		this(schemaVersion, sessionId, droneId, seq, timestamp, position, velocity, battery, gps, status, home,
				attitude, terrain, navigation, null);
	}

	/**
	 * The fault injections (FAULT_* commands) in effect on a SITL aircraft, read by the edge adapter from the
	 * simulator's parameters when it connects and after every FAULT_* command; added without a schema version
	 * change. The whole object is null when the adapter could read none of them (not SITL, older adapter); a
	 * field is null when its parameter did not answer. A fault stays until FAULT_RESET, also across a SITL restart
	 * (the parameters are kept in its EEPROM).
	 *
	 * @param batteryDrain           BATT_AMP_PERVLT is not SITL's 17: the battery percentage falls faster
	 * @param batteryDrainFactor     how many times faster (BATT_AMP_PERVLT / 17)
	 * @param batteryCapacityLimited SIM_BATT_CAP_AH is not 0 (unlimited): the simulated pack runs flat
	 * @param batteryCapacityAh      SIM_BATT_CAP_AH
	 * @param gpsLoss                the simulated GPS is off (SIM_GPS1_ENABLE=0 or SIM_GPS_DISABLE=1)
	 * @param lowRtlAltitude         the RTL altitude (RTL_ALTITUDE, or ALT_HOLD_RTL before ArduPlane 4.5) is 20 m or lower (FAULT_LOW_ALTITUDE)
	 * @param rtlAltitudeM           the RTL altitude in metres, whichever parameter it was read from
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record SimFaults(Boolean batteryDrain, Double batteryDrainFactor, Boolean batteryCapacityLimited,
			Double batteryCapacityAh, Boolean gpsLoss, Boolean lowRtlAltitude, Double rtlAltitudeM) {
	}

	/** The terrain under the drone, as terrainStatus says (MAVLink TERRAIN_REPORT). */
	public static final String TERRAIN_OK = "OK";

	/**
	 * The ground under the drone (MAVLink TERRAIN_REPORT); added without a schema version change.
	 *
	 * @param terrainHeight metres above mean sea level of the ground; null unless terrainStatus is OK
	 * @param agl           metres above that ground; null unless terrainStatus is OK
	 * @param terrainStatus OK, PENDING (terrain blocks still loading) or UNAVAILABLE (no terrain report)
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Terrain(Double terrainHeight, Double agl, String terrainStatus) {

		/** agl when the terrain data is OK, otherwise null. */
		public Double knownAgl() {
			return TERRAIN_OK.equals(terrainStatus) ? agl : null;
		}

	}

	/**
	 * The autopilot's navigation (MAVLink NAV_CONTROLLER_OUTPUT); added without a schema version change.
	 *
	 * @param xtrackError metres off the line to the current waypoint, signed
	 * @param wpDist      metres to the current waypoint
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Navigation(Double xtrackError, Double wpDist) {
	}

	/**
	 * Roll and pitch in degrees (MAVLink ATTITUDE); added without a schema version change, null when unknown.
	 *
	 * @param roll  positive when the right wing is down
	 * @param pitch positive when the nose is up
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Attitude(Double roll, Double pitch) {
	}

	/** The autopilot's home (MAVLink HOME_POSITION); the fields are null until the autopilot sent it. */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Home(Double lat, Double lon, Double altMsl) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Position(Double lat, Double lon, Double altMsl, Double altRel, Double heading) {
	}

	/**
	 * @param climbRate m/s, positive when climbing (VFR_HUD)
	 * @param vn        ground velocity towards north, m/s (GLOBAL_POSITION_INT.vx); added without a schema version
	 *                  change, null from older adapters. Unlike the heading (yaw) it is the track over the ground,
	 *                  the wind's crab angle included
	 * @param ve        ground velocity towards east, m/s (GLOBAL_POSITION_INT.vy)
	 * @param vd        vertical velocity, m/s, positive when DESCENDING (GLOBAL_POSITION_INT.vz, NED)
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Velocity(Double groundSpeed, Double airSpeed, Double climbRate, Double vn, Double ve, Double vd) {

		/** Without the NED ground velocity (unknown; publishers before it was added). */
		public Velocity(Double groundSpeed, Double airSpeed, Double climbRate) {
			this(groundSpeed, airSpeed, climbRate, null, null, null);
		}

	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Battery(Integer percent, Double voltage) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Gps(Integer fixType, Integer satellites) {
	}

	/**
	 * @param fenceBreached    the autopilot's own (onboard) fence is breached now; from MAVLink FENCE_STATUS,
	 *                         which only arrives while that fence is enabled
	 * @param fenceBreachCount breaches the autopilot counted since it booted
	 * @param missionSeq       the mission item the autopilot flies to now (MAVLink MISSION_CURRENT.seq;
	 *                         0 is the home item, 1 the first waypoint)
	 */
	@JsonIgnoreProperties(ignoreUnknown = true)
	public record Status(String mode, Boolean armed, Boolean fenceBreached, Integer fenceBreachCount,
			Integer missionSeq) {

		/** Without the onboard fence fields and the mission item (unknown). */
		public Status(String mode, Boolean armed) {
			this(mode, armed, null, null, null);
		}

		/** Without the mission item (unknown). */
		public Status(String mode, Boolean armed, Boolean fenceBreached, Integer fenceBreachCount) {
			this(mode, armed, fenceBreached, fenceBreachCount, null);
		}

	}

}
