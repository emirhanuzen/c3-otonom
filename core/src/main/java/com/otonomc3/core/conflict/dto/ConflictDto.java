package com.otonomc3.core.conflict.dto;

import java.time.Instant;

import com.otonomc3.core.alarm.rule.AlarmSeverity;

/**
 * The live geometry of a pair of drones with an active COLLISION_RISK alarm, sent on /topic/conflicts every
 * evaluation (1 Hz) and returned by GET /api/conflicts. It changes every second, so it is not stored with the
 * alarm. Distances in metres, rounded to 0.1 m; times in seconds, rounded to 0.1 s.
 *
 * @param droneId        the pair's smaller id (the alarm's droneId)
 * @param peerDroneId    the pair's larger id (the alarm's peerDroneId)
 * @param alarmId        the active alarm
 * @param severity       the alarm's severity
 * @param tCpaS          seconds to the closest approach; 0 once it is passed or the condition has gone while the
 *                       alarm waits to clear (hysteresis)
 * @param tLosS          seconds until the pair enters the protection cylinder of its severity (0: inside now),
 *                       null when it does not within the lookahead
 * @param horizontalM    horizontal distance now
 * @param verticalM      vertical distance now
 * @param cpaHorizontalM horizontal distance at the closest approach
 * @param cpaVerticalM   vertical distance at the closest approach
 * @param cpa1           where drone droneId is predicted at the closest approach
 * @param cpa2           where drone peerDroneId is predicted at the closest approach
 * @param stale          one of the drones is not ONLINE: the values are those of the last fresh computation
 * @param computedAt     when the values were computed
 */
public record ConflictDto(
		int droneId,
		int peerDroneId,
		long alarmId,
		AlarmSeverity severity,
		double tCpaS,
		Double tLosS,
		double horizontalM,
		double verticalM,
		double cpaHorizontalM,
		double cpaVerticalM,
		ConflictPointDto cpa1,
		ConflictPointDto cpa2,
		boolean stale,
		Instant computedAt) {
}
