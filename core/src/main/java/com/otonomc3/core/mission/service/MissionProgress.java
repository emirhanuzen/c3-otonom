package com.otonomc3.core.mission.service;

import java.util.List;

import com.otonomc3.core.mission.dto.MissionWaypointDto;

/**
 * How far a drone is along its mission, by distance.
 *
 * <p>The fraction is the length of the legs already flown plus the part of the current leg
 * covered so far (the drone's position projected onto the leg, clamped to it), divided by the
 * mission's total length. A looped mission's length includes the closing leg from the last
 * waypoint back to the first.
 *
 * <p>The deviation is how far the drone is from the planned line of the leg it flies (the shortest
 * distance to that leg): the gap between the flown track and the planned route right now.
 *
 * @param fraction   0..1
 * @param lap        the lap being flown (1 = first) of a looped mission; null for other missions
 * @param deviationM metres from the current leg; null without a position or while no leg is flown
 *                   (before the first waypoint, after the last one of an open mission)
 * @param phase      where the drone is in the mission (see {@link Phase})
 * @param toFirstM   metres from the drone to the first waypoint while it flies there (APPROACH); null
 *                   otherwise or without a position
 */
public record MissionProgress(double fraction, Integer lap, Double deviationM, Phase phase, Double toFirstM) {

	/**
	 * APPROACH: flying to the first waypoint, before the mission's first leg (the fraction stays 0 until
	 * it is reached); ACTIVE: on the mission's legs; COMPLETED: an open mission's last waypoint reached;
	 * STOPPED: the mission is not flown any more (the drone left AUTO, or another mission, route or GOTO
	 * replaced it on board) before it was completed.
	 */
	public enum Phase {
		APPROACH, ACTIVE, COMPLETED, STOPPED
	}

	/** An ACTIVE progress without a deviation. */
	public MissionProgress(double fraction, Integer lap) {
		this(fraction, lap, null);
	}

	/** An ACTIVE progress. */
	public MissionProgress(double fraction, Integer lap, Double deviationM) {
		this(fraction, lap, deviationM, Phase.ACTIVE, null);
	}

	/** The same progress in another phase (the distance to the first waypoint only belongs to APPROACH). */
	public MissionProgress withPhase(Phase newPhase) {
		return new MissionProgress(newPhase == Phase.COMPLETED ? 1 : fraction, lap, deviationM, newPhase,
				newPhase == Phase.APPROACH ? toFirstM : null);
	}

	/** Mean Earth radius (m). */
	private static final double EARTH_RADIUS_M = 6_371_008.8;
	/**
	 * Within this of an open mission's last waypoint (a NAV_LOITER_UNLIM, circled at the autopilot's loiter
	 * radius, 60 m by default) while flying to it, the mission counts as completed.
	 */
	static final double COMPLETED_RADIUS_M = 150;

	/**
	 * The progress of a drone that flies to mission item {@code seq} (MAVLink MISSION_CURRENT:
	 * 1 = first waypoint; n + 1 is a looped mission's DO_JUMP).
	 *
	 * @param lat   the drone's position; null: the current leg counts as not started
	 * @param wraps how often a looped mission went from its last item back to the first
	 * @return null when the mission has no length or seq is unknown
	 */
	public static MissionProgress of(List<MissionWaypointDto> waypoints, boolean loop, Integer seq, Double lat,
			Double lon, int wraps) {
		int n = waypoints.size();
		if (seq == null || n < 2) {
			return null;
		}
		double[] legs = legLengths(waypoints, loop);
		double total = 0;
		for (double leg : legs) {
			total += leg;
		}
		if (total <= 0) {
			return null;
		}
		boolean closingLeg = loop && ((seq == 1 && wraps > 0) || seq > n);
		Integer lap = loop ? (closingLeg && seq == 1 ? wraps : wraps + 1) : null;
		if (closingLeg) {
			double closing = legs[n - 1];
			double covered = closing * along(waypoints.get(n - 1), waypoints.get(0), lat, lon);
			return new MissionProgress(clamp((total - closing + covered) / total), lap,
					offLeg(waypoints.get(n - 1), waypoints.get(0), lat, lon));
		}
		if (seq <= 1) {
			Double toFirst = lat == null || lon == null ? null
					: distance(new MissionWaypointDto(lat, lon, 0.0), waypoints.getFirst());
			return new MissionProgress(0, lap, null, Phase.APPROACH, toFirst);
		}
		if (seq > n) {
			return new MissionProgress(1, lap, null, loop ? Phase.ACTIVE : Phase.COMPLETED, null);
		}
		int target = seq - 1;
		double done = 0;
		for (int i = 0; i < target - 1; i++) {
			done += legs[i];
		}
		double current = legs[target - 1] * along(waypoints.get(target - 1), waypoints.get(target), lat, lon);
		MissionProgress progress = new MissionProgress(clamp((done + current) / total), lap,
				offLeg(waypoints.get(target - 1), waypoints.get(target), lat, lon));
		boolean atTheEnd = !loop && seq == n && lat != null && lon != null
				&& distance(new MissionWaypointDto(lat, lon, 0.0), waypoints.get(n - 1)) <= COMPLETED_RADIUS_M;
		return atTheEnd ? progress.withPhase(Phase.COMPLETED) : progress;
	}

	/**
	 * The last mission item of a mission of this many waypoints: the last waypoint, or a loop's DO_JUMP after
	 * it. Any later item (the landing sequence, LandingQueue) is not part of the mission's progress.
	 */
	public static int lastItem(int waypointCount, boolean loop) {
		return loop ? waypointCount + 1 : waypointCount;
	}

	/** Leg i goes from waypoint i to i + 1; a loop's last leg closes the mission. */
	static double[] legLengths(List<MissionWaypointDto> waypoints, boolean loop) {
		int n = waypoints.size();
		double[] legs = new double[loop ? n : n - 1];
		for (int i = 0; i < legs.length; i++) {
			legs[i] = distance(waypoints.get(i), waypoints.get((i + 1) % n));
		}
		return legs;
	}

	/** Haversine distance (m). */
	static double distance(MissionWaypointDto a, MissionWaypointDto b) {
		double dLat = Math.toRadians(b.lat() - a.lat());
		double dLon = Math.toRadians(b.lon() - a.lon());
		double h = Math.pow(Math.sin(dLat / 2), 2)
				+ Math.cos(Math.toRadians(a.lat())) * Math.cos(Math.toRadians(b.lat())) * Math.pow(Math.sin(dLon / 2), 2);
		return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(h)));
	}

	/**
	 * Where the position falls along the leg a -> b, 0..1, in a local flat projection around a
	 * (legs are a few km at most). 0 without a position.
	 */
	static double along(MissionWaypointDto a, MissionWaypointDto b, Double lat, Double lon) {
		if (lat == null || lon == null) {
			return 0;
		}
		double cos = Math.cos(Math.toRadians(a.lat()));
		double bx = (b.lon() - a.lon()) * cos;
		double by = b.lat() - a.lat();
		double px = (lon - a.lon()) * cos;
		double py = lat - a.lat();
		double length2 = bx * bx + by * by;
		return length2 == 0 ? 1 : clamp((px * bx + py * by) / length2);
	}

	/** Metres from the position to the leg a -> b (to its nearest end beyond them); null without a position. */
	static Double offLeg(MissionWaypointDto a, MissionWaypointDto b, Double lat, Double lon) {
		if (lat == null || lon == null) {
			return null;
		}
		double perDegLat = Math.toRadians(EARTH_RADIUS_M);
		double perDegLon = perDegLat * Math.cos(Math.toRadians(a.lat()));
		double bx = (b.lon() - a.lon()) * perDegLon;
		double by = (b.lat() - a.lat()) * perDegLat;
		double px = (lon - a.lon()) * perDegLon;
		double py = (lat - a.lat()) * perDegLat;
		double length2 = bx * bx + by * by;
		double t = length2 == 0 ? 0 : clamp((px * bx + py * by) / length2);
		return Math.hypot(px - t * bx, py - t * by);
	}

	private static double clamp(double value) {
		return Math.max(0, Math.min(1, value));
	}

}
