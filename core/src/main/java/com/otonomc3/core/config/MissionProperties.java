package com.otonomc3.core.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How missions and routes are flown, under {@code otonom.mission.*}. The first three go to the edge
 * adapter with every ROUTE and MISSION_UPLOAD (docs/contracts/command-v1.md).
 *
 * @param altitudeFrame what the waypoint altitudes are measured from: TERRAIN (above the ground under the
 *                      waypoint, the autopilot follows the terrain) or RELATIVE (above home)
 * @param wpRadiusM     the autopilot's WP_RADIUS: a waypoint counts as reached within this many metres
 * @param l1Period      the autopilot's NAVL1_PERIOD (s): smaller tracks the line more tightly
 * @param sharpTurnDeg  a turn between two legs sharper than this many degrees gets a validation warning
 * @param turnRadiusM   the turn radius corner smoothing plans with (m)
 */
@ConfigurationProperties("otonom.mission")
public record MissionProperties(
		@DefaultValue("TERRAIN") AltitudeFrame altitudeFrame,
		@DefaultValue("40") double wpRadiusM,
		@DefaultValue("15") double l1Period,
		@DefaultValue("120") double sharpTurnDeg,
		@DefaultValue("120") double turnRadiusM) {

	/** The altFrame param of GOTO, ROUTE, MISSION_UPLOAD and LAND (TERRAIN falls back to RELATIVE per drone). */
	public enum AltitudeFrame {
		TERRAIN, RELATIVE
	}

	public MissionProperties {
		if (!(wpRadiusM >= 1 && wpRadiusM <= 500)) {
			throw new IllegalArgumentException("otonom.mission.wp-radius-m must be between 1 and 500, was " + wpRadiusM);
		}
		if (!(l1Period >= 5 && l1Period <= 60)) {
			throw new IllegalArgumentException("otonom.mission.l1-period must be between 5 and 60, was " + l1Period);
		}
		if (!(sharpTurnDeg > 0 && sharpTurnDeg < 180)) {
			throw new IllegalArgumentException("otonom.mission.sharp-turn-deg must be between 0 and 180, was "
					+ sharpTurnDeg);
		}
		if (!(turnRadiusM > 0)) {
			throw new IllegalArgumentException("otonom.mission.turn-radius-m must be positive, was " + turnRadiusM);
		}
	}

	/** The defaults, as in application.properties. */
	public static MissionProperties defaults() {
		return new MissionProperties(AltitudeFrame.TERRAIN, 40, 15, 120, 120);
	}

}
