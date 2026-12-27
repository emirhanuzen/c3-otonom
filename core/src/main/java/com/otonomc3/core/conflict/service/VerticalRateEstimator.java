package com.otonomc3.core.conflict.service;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * The sustained vertical speed of each drone (docs/design/carpisma-uyarisi.md, section 3.8): what the collision
 * warning may carry on for the whole lookahead. A single sample tells a pitch manoeuvre of a second as readily as a
 * climb; carried 30 s ahead, 2 m/s of the former "closes" 60 m of vertical separation.
 *
 * <p>Per sample the rate is the smaller of this and the previous sample's vertical speed when both climb or both
 * descend, else 0. Only the extrapolation is affected: the altitudes now are always taken as they are. A drone seen
 * for the first time, or again after more than {@link TurnRateEstimator#MAX_GAP} between its messages, is taken at
 * its own value. The same message seen again changes nothing.
 *
 * <p>Not thread-safe: only the alarm evaluation, which never runs concurrently, updates it.
 */
class VerticalRateEstimator {

	private final Map<Integer, Sample> samples = new HashMap<>();

	/**
	 * Takes one sample of a drone and returns the vertical speed to predict it with, m/s, positive when climbing.
	 *
	 * @param timestamp the message's time
	 * @param vUp       the message's vertical speed, m/s, positive when climbing
	 */
	double update(int droneId, Instant timestamp, double vUp) {
		if (timestamp == null) {
			samples.remove(droneId);
			return vUp;
		}
		Sample previous = samples.get(droneId);
		Duration gap = previous == null ? null : Duration.between(previous.timestamp(), timestamp);
		if (gap != null && (gap.isZero() || gap.isNegative())) {
			return previous.sustained(); // the same message again
		}
		double sustained = gap == null || gap.compareTo(TurnRateEstimator.MAX_GAP) > 0 ? vUp
				: sustained(previous.vUp(), vUp);
		samples.put(droneId, new Sample(timestamp, vUp, sustained));
		return sustained;
	}

	/** Forgets every drone not in ids. */
	void retain(Set<Integer> ids) {
		samples.keySet().retainAll(ids);
	}

	private static double sustained(double previous, double current) {
		if (previous * current <= 0) {
			return 0;
		}
		return Math.abs(previous) < Math.abs(current) ? previous : current;
	}

	private record Sample(Instant timestamp, double vUp, double sustained) {
	}

}
