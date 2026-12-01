package com.otonomc3.core.mission.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.otonomc3.core.mission.dto.MissionWaypointDto;

/**
 * Turns between the legs of a mission, without zones or a database.
 *
 * <p>The turn at a waypoint is the change of direction between the leg that ends there and the
 * leg that starts there, 0° (straight on) to 180° (back the same way). A fixed-wing plane cannot
 * turn on the spot: with a sharp turn it overshoots the waypoint and swings wide of the next leg.
 *
 * <p>Corner smoothing keeps the sharp waypoint and adds two points after it that split the turn:
 * the plane goes on straight past the corner for one turn radius (p1), then sideways toward the
 * turn by one turn radius (p2), and from there to the next waypoint. The single sharp turn becomes
 * a 90° turn at p1 and a smaller one at p2. Corners whose legs are shorter than two turn radii are
 * left alone (there is no room).
 *
 * <p>Distances use a flat projection around the corner (legs are a few km at most).
 */
public final class MissionGeometry {

	/** Mean Earth radius (m). */
	private static final double EARTH_RADIUS_M = 6_371_008.8;
	private static final double M_PER_DEG_LAT = Math.toRadians(EARTH_RADIUS_M);

	private MissionGeometry() {
	}

	/** A waypoint (0 = first) where the mission turns by this many degrees. */
	public record Turn(int index, double degrees) {
	}

	/**
	 * @param waypoints the smoothed mission
	 * @param added     indices in {@code waypoints} of the points added before or by the smoothing
	 */
	public record Smoothed(List<MissionWaypointDto> waypoints, List<Integer> added) {
	}

	/** The waypoints with a turn sharper than limitDeg; a loop's first and last waypoints are corners too. */
	public static List<Turn> sharpTurns(List<MissionWaypointDto> waypoints, boolean loop, double limitDeg) {
		List<Turn> turns = new ArrayList<>();
		int n = waypoints.size();
		for (int i = 0; i < n; i++) {
			Double degrees = turnAt(waypoints, loop, i);
			if (degrees != null && degrees > limitDeg) {
				turns.add(new Turn(i, degrees));
			}
		}
		return turns;
	}

	/** The turn at waypoint i, or null where there is none (the ends of an open mission, a zero-length leg). */
	static Double turnAt(List<MissionWaypointDto> waypoints, boolean loop, int i) {
		int n = waypoints.size();
		if (n < 2) {
			return null;
		}
		Integer previous = i > 0 ? Integer.valueOf(i - 1) : (loop ? Integer.valueOf(n - 1) : null);
		Integer next = i < n - 1 ? Integer.valueOf(i + 1) : (loop ? Integer.valueOf(0) : null);
		if (previous == null || next == null) {
			return null;
		}
		MissionWaypointDto corner = waypoints.get(i);
		double[] in = local(corner, waypoints.get(previous));
		double[] out = local(corner, waypoints.get(next));
		// in points back to the previous waypoint; the incoming direction is its opposite.
		double inX = -in[0];
		double inY = -in[1];
		double inLength = Math.hypot(inX, inY);
		double outLength = Math.hypot(out[0], out[1]);
		if (inLength == 0 || outLength == 0) {
			return null;
		}
		double cos = (inX * out[0] + inY * out[1]) / (inLength * outLength);
		return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, cos))));
	}

	/**
	 * Smooths every corner sharper than limitDeg (see the class comment).
	 *
	 * @param alreadyAdded indices of points added before (e.g. detours), kept in the result's added list
	 */
	public static Smoothed smoothCorners(List<MissionWaypointDto> waypoints, boolean loop, double limitDeg,
			double radiusM, Set<Integer> alreadyAdded) {
		List<MissionWaypointDto> result = new ArrayList<>();
		List<Integer> added = new ArrayList<>();
		int n = waypoints.size();
		for (int i = 0; i < n; i++) {
			MissionWaypointDto corner = waypoints.get(i);
			if (alreadyAdded.contains(i)) {
				added.add(result.size());
			}
			result.add(corner);
			Double degrees = turnAt(waypoints, loop, i);
			if (degrees == null || degrees <= limitDeg) {
				continue;
			}
			MissionWaypointDto previous = waypoints.get(i > 0 ? i - 1 : n - 1);
			MissionWaypointDto next = waypoints.get(i < n - 1 ? i + 1 : 0);
			double[] in = local(corner, previous);
			double[] out = local(corner, next);
			double inLength = Math.hypot(in[0], in[1]);
			double outLength = Math.hypot(out[0], out[1]);
			if (inLength < 2 * radiusM || outLength < 2 * radiusM) {
				continue;
			}
			// u: the incoming direction; side: unit normal toward the side the mission turns to.
			double ux = -in[0] / inLength;
			double uy = -in[1] / inLength;
			double cross = ux * out[1] - uy * out[0];
			double sideX = cross > 0 ? -uy : uy;
			double sideY = cross > 0 ? ux : -ux;
			double[] p1 = { ux * radiusM, uy * radiusM };
			double[] p2 = { p1[0] + sideX * radiusM, p1[1] + sideY * radiusM };
			added.add(result.size());
			result.add(fromLocal(corner, p1));
			added.add(result.size());
			result.add(fromLocal(corner, p2));
		}
		return new Smoothed(result, added);
	}

	/** x metres east, y metres north of origin. */
	private static double[] local(MissionWaypointDto origin, MissionWaypointDto point) {
		double perDegLon = M_PER_DEG_LAT * Math.cos(Math.toRadians(origin.lat()));
		return new double[] { (point.lon() - origin.lon()) * perDegLon, (point.lat() - origin.lat()) * M_PER_DEG_LAT };
	}

	/** The point x/y metres from origin, at origin's altitude. */
	private static MissionWaypointDto fromLocal(MissionWaypointDto origin, double[] xy) {
		double perDegLon = M_PER_DEG_LAT * Math.cos(Math.toRadians(origin.lat()));
		return new MissionWaypointDto(round7(origin.lat() + xy[1] / M_PER_DEG_LAT),
				round7(origin.lon() + xy[0] / perDegLon), origin.alt());
	}

	private static double round7(double value) {
		return Math.round(value * 1e7) / 1e7;
	}

}
