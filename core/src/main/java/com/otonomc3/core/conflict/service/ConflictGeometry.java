package com.otonomc3.core.conflict.service;

import java.util.OptionalDouble;

/**
 * The geometry of the collision warning (docs/design/carpisma-uyarisi.md, sections 3.2, 3.3 and 3.6): two drones
 * moving at constant speeds, compared in a local flat plane at their mid latitude (equirectangular: x east,
 * y north, z up). Below 10 km the error against the geodesic is under 0.1 %. In straight lines the closest approach
 * and the loss of separation are solved exactly; when a drone is turning (a {@link Track} with a turn rate) its arc is
 * sampled every {@link #SAMPLE_STEP_S} instead ({@link #path}). Pure computation, no Spring.
 */
public final class ConflictGeometry {

	public static final double EARTH_RADIUS_M = 6_371_000;
	/** A relative horizontal speed below this (squared, (m/s)²) counts as none: the pair keeps its distance. */
	private static final double MIN_RELATIVE_SPEED_SQ = 1e-6;
	/** A relative vertical speed below this (m/s) counts as none. */
	private static final double MIN_RELATIVE_VERTICAL_SPEED = 1e-3;
	/** The time step of a sampled path (s): at 44 m/s closing speed 11 m, well inside the 50 m critical radius. */
	public static final double SAMPLE_STEP_S = 0.25;

	private ConflictGeometry() {
	}

	/**
	 * One drone's predicted motion.
	 *
	 * @param lat           degrees, at the evaluation time (moved forward by the data's age)
	 * @param lon           degrees
	 * @param altMsl        metres above mean sea level (the same reference for every drone)
	 * @param vn            ground velocity towards north, m/s
	 * @param ve            ground velocity towards east, m/s
	 * @param vUp           vertical velocity, m/s, positive when climbing
	 * @param velocityKnown false: no velocity was known, the drone only has a position (vn, ve, vUp are 0)
	 * @param turnRateRadS  the turn rate it is predicted with, rad/s, positive to the right; 0 flies straight on
	 * @param turnLeftRad   how much more it turns (the turn limit, less what it has turned since); then straight on
	 */
	public record Track(double lat, double lon, double altMsl, double vn, double ve, double vUp,
			boolean velocityKnown, double turnRateRadS, double turnLeftRad) {

		/** A drone flying straight on. */
		public Track(double lat, double lon, double altMsl, double vn, double ve, double vUp, boolean velocityKnown) {
			this(lat, lon, altMsl, vn, ve, vUp, velocityKnown, 0, 0);
		}

		/** The same drone turning at this rate (rad/s, positive to the right) for at most limitRad. */
		public Track turning(double rateRadS, double limitRad) {
			return new Track(lat, lon, altMsl, vn, ve, vUp, velocityKnown, rateRadS, limitRad);
		}

		/** The same drone with this vertical speed (m/s, positive when climbing). */
		public Track climbing(double rateUp) {
			return new Track(lat, lon, altMsl, vn, ve, rateUp, velocityKnown, turnRateRadS, turnLeftRad);
		}

		/** True while the drone is predicted along an arc. */
		public boolean isTurning() {
			return turnRateRadS != 0 && turnLeftRad > 0 && horizontalSpeed() > 0;
		}

		/**
		 * Where the drone is after this many seconds: along its arc (constant speed, the course changing at the
		 * turn rate) until the turn limit is used up, then straight on; in a straight line when it does not turn.
		 */
		public Track after(double seconds) {
			double north = 0;
			double east = 0;
			double newVn = vn;
			double newVe = ve;
			double left = turnLeftRad;
			double straight = seconds;
			if (isTurning() && seconds > 0) {
				double turnTime = Math.min(seconds, turnLeftRad / Math.abs(turnRateRadS));
				double speed = horizontalSpeed();
				double from = Math.atan2(ve, vn);
				double to = from + turnRateRadS * turnTime;
				north = speed / turnRateRadS * (Math.sin(to) - Math.sin(from));
				east = speed / turnRateRadS * (Math.cos(from) - Math.cos(to));
				newVn = speed * Math.cos(to);
				newVe = speed * Math.sin(to);
				left = turnLeftRad - Math.abs(turnRateRadS) * turnTime;
				straight = seconds - turnTime;
			}
			north += newVn * straight;
			east += newVe * straight;
			double newLat = lat + Math.toDegrees(north / EARTH_RADIUS_M);
			double newLon = lon + Math.toDegrees(east / (EARTH_RADIUS_M * Math.cos(Math.toRadians(lat))));
			boolean stillTurning = left > 1e-9;
			return new Track(newLat, newLon, altMsl + vUp * seconds, newVn, newVe, vUp, velocityKnown,
					stillTurning ? turnRateRadS : 0, stillTurning ? left : 0);
		}

		public double horizontalSpeed() {
			return Math.hypot(vn, ve);
		}

	}

	/**
	 * Drone b relative to drone a: position r = b - a and velocity v = vb - va, metres and m/s in the local plane.
	 */
	public record Relative(double x, double y, double z, double vx, double vy, double vz) {

		public double horizontalDistance() {
			return Math.hypot(x, y);
		}

		public double verticalDistance() {
			return Math.abs(z);
		}

		/** The same pair without any velocity: only the distance now counts. */
		public Relative still() {
			return new Relative(x, y, z, 0, 0, 0);
		}

	}

	/**
	 * The closest point of approach horizontally within [0, horizon].
	 *
	 * @param tCpaS       seconds to it; 0 when the pair does not get closer (moving apart, or the same velocity)
	 * @param horizontalM horizontal distance then
	 * @param verticalM   vertical distance then
	 */
	public record ClosestApproach(double tCpaS, double horizontalM, double verticalM) {
	}

	/** b relative to a, in a plane at their mid latitude. */
	public static Relative relative(Track a, Track b) {
		double midLat = Math.toRadians((a.lat() + b.lat()) / 2);
		double x = Math.toRadians(b.lon() - a.lon()) * Math.cos(midLat) * EARTH_RADIUS_M;
		double y = Math.toRadians(b.lat() - a.lat()) * EARTH_RADIUS_M;
		return new Relative(x, y, b.altMsl() - a.altMsl(), b.ve() - a.ve(), b.vn() - a.vn(), b.vUp() - a.vUp());
	}

	/**
	 * t_cpa = clamp(-(r·v) / |v|², 0, T); with no relative speed t_cpa = 0 (the distance now holds).
	 */
	public static ClosestApproach closestApproach(Relative r, double horizonS) {
		double speedSq = r.vx() * r.vx() + r.vy() * r.vy();
		double t = speedSq < MIN_RELATIVE_SPEED_SQ ? 0
				: clamp(-(r.x() * r.vx() + r.y() * r.vy()) / speedSq, 0, horizonS);
		return new ClosestApproach(t, Math.hypot(r.x() + r.vx() * t, r.y() + r.vy() * t),
				Math.abs(r.z() + r.vz() * t));
	}

	/**
	 * The first moment within [0, horizon] at which b is inside a's protection cylinder (horizontal radius,
	 * vertical half height): |r + v t| < radius and |Δz + Δvz t| < halfHeight at the same t. Not just at the
	 * closest point: a drone climbing under the other may cross the cylinder away from the horizontal CPA.
	 * 0 when the pair is inside now; empty when it never is within the horizon.
	 */
	public static OptionalDouble lossOfSeparation(Relative r, double radiusM, double halfHeightM, double horizonS) {
		double from = 0;
		double to = horizonS;
		// Horizontal: |r + v t|² < R²  <=>  a t² + b t + c < 0.
		double a = r.vx() * r.vx() + r.vy() * r.vy();
		double b = 2 * (r.x() * r.vx() + r.y() * r.vy());
		double c = r.x() * r.x() + r.y() * r.y() - radiusM * radiusM;
		if (a < MIN_RELATIVE_SPEED_SQ) {
			if (c >= 0) {
				return OptionalDouble.empty();
			}
		} else {
			double discriminant = b * b - 4 * a * c;
			if (discriminant <= 0) {
				return OptionalDouble.empty();
			}
			double root = Math.sqrt(discriminant);
			from = Math.max(from, (-b - root) / (2 * a));
			to = Math.min(to, (-b + root) / (2 * a));
		}
		// Vertical: |Δz + Δvz t| < V.
		if (Math.abs(r.vz()) < MIN_RELATIVE_VERTICAL_SPEED) {
			if (Math.abs(r.z()) >= halfHeightM) {
				return OptionalDouble.empty();
			}
		} else {
			double t1 = (-halfHeightM - r.z()) / r.vz();
			double t2 = (halfHeightM - r.z()) / r.vz();
			from = Math.max(from, Math.min(t1, t2));
			to = Math.min(to, Math.max(t1, t2));
		}
		return from < to ? OptionalDouble.of(from) : OptionalDouble.empty();
	}

	/**
	 * The pair sampled along its tracks (arcs included) at t = 0, {@link #SAMPLE_STEP_S}, ..., horizon: b relative
	 * to a, horizontal distance and signed vertical distance (b - a) at each t.
	 */
	public record Path(double[] times, double[] horizontalM, double[] verticalM) {
	}

	public static Path path(Track a, Track b, double horizonS) {
		int steps = (int) Math.ceil(horizonS / SAMPLE_STEP_S - 1e-9);
		double[] times = new double[steps + 1];
		double[] horizontal = new double[steps + 1];
		double[] vertical = new double[steps + 1];
		for (int i = 0; i <= steps; i++) {
			double t = Math.min(i * SAMPLE_STEP_S, horizonS);
			Relative r = relative(a.after(t), b.after(t));
			times[i] = t;
			horizontal[i] = r.horizontalDistance();
			vertical[i] = r.z();
		}
		return new Path(times, horizontal, vertical);
	}

	/** The sampled closest approach: the first sample with the smallest horizontal distance (t 0: not approaching). */
	public static ClosestApproach closestApproach(Path path) {
		int best = 0;
		for (int i = 1; i < path.times().length; i++) {
			if (path.horizontalM()[i] < path.horizontalM()[best] - 1e-9) {
				best = i;
			}
		}
		return new ClosestApproach(path.times()[best], path.horizontalM()[best], Math.abs(path.verticalM()[best]));
	}

	/** The first sample inside the cylinder (both distances below their limits), or empty. */
	public static OptionalDouble lossOfSeparation(Path path, double radiusM, double halfHeightM) {
		for (int i = 0; i < path.times().length; i++) {
			if (path.horizontalM()[i] < radiusM && Math.abs(path.verticalM()[i]) < halfHeightM) {
				return OptionalDouble.of(path.times()[i]);
			}
		}
		return OptionalDouble.empty();
	}

	private static double clamp(double value, double min, double max) {
		return Math.max(min, Math.min(max, value));
	}

}
